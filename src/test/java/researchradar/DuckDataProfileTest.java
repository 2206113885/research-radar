/* DuckDB 固定样本回归。独立核对统计口径、文件格式、访问设置与实际子进程。 */
package researchradar;

import java.nio.file.*;
import java.sql.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 固定输入给出可手工复算的行数、频数、缺失和数字分布。 */
class DuckDataProfileTest {
    @TempDir Path directory;

    /** 带跨行 Unicode、逗号、双引号、空字符串、缺失和重复的数据。 */
    static final String CSV="category,value,note\nA,1,\"跨行\n中文\"\nB,3,\"\"\n"
            +"A,1,\"跨行\n中文\"\nB,,\n\"C,quoted\",5,\"a \"\"quote\"\"\"\n";

    @Test void csvExactQualityAndNumerics() throws Exception {
        Path data=Files.writeString(directory.resolve("fixture.csv"),CSV);
        var report=DuckDataProfile.profile(data,"csv",10);
        assertEquals("complete",report.path("status").asText());
        assertEquals(5,report.path("rows").asInt());
        assertEquals(1,report.path("duplicateRows").asInt());
        assertEquals(1,report.at("/columns/2/nulls").asInt());
        assertEquals(1,report.at("/columns/2/text/empty").asInt());
        assertEquals(5,report.at("/preview/0/2").asText().length());
        assertEquals("C,quoted",report.at("/preview/4/0").asText());
        assertEquals("a \"quote\"",report.at("/preview/4/2").asText());
        assertEquals(2,report.at("/columns/0/top/0/count").asInt());
        assertEquals(.4,report.at("/columns/0/top/0/ratio").asDouble());
        assertEquals(3,report.at("/columns/0/distinct").asInt());
        assertEquals("1",report.at("/columns/1/numeric/min").asText());
        assertEquals("5",report.at("/columns/1/numeric/max").asText());
        assertEquals(2.5,report.at("/columns/1/numeric/mean").asDouble());
        assertEquals(2,report.at("/columns/1/numeric/median").asDouble());
        assertEquals(Math.sqrt(2.75),report.at("/columns/1/numeric/populationStddev").asDouble(),1e-12);
        assertEquals(1,report.at("/columns/1/numeric/q25").asDouble());
        assertEquals(3.5,report.at("/columns/1/numeric/q75").asDouble());
        assertEquals(9,report.at("/columns/2/text/maxLength").asInt());
    }

    @Test void prefixUsesAnExtraRowAndKeepsOrder() throws Exception {
        Path data=Files.writeString(directory.resolve("fixture.csv"),"repo,value\na,30\nb,20\nc,10\n");
        var report=DuckDataProfile.profile(data,"csv",2);
        assertEquals("limited",report.path("status").asText());
        assertEquals(2,report.path("rows").asInt());
        assertEquals("a",report.at("/preview/0/0").asText());
        assertEquals("b",report.at("/preview/1/0").asText());
        assertEquals("20",report.at("/columns/1/numeric/min").asText());
        assertEquals("complete",DuckDataProfile.profile(data,"csv",3).path("status").asText());
    }

    @Test void jsonArrayKeepsStructAndListSchema() throws Exception {
        Path data=Files.writeString(directory.resolve("input.json"),
                "[{\"meta\":{\"x\":1},\"tags\":[\"a\"]},{\"meta\":null,\"tags\":[]}]");
        var report=DuckDataProfile.profile(data,"json",20);
        assertEquals(2,report.path("rows").asInt());
        assertTrue(report.at("/columns/0/type").asText().startsWith("STRUCT"));
        assertEquals(1,report.at("/columns/0/nulls").asInt());
        assertEquals("VARCHAR[]",report.at("/columns/1/type").asText());
        assertTrue(report.at("/columns/1/distinct").isMissingNode());
    }

    /** 相同解析规则下，前缀与完整文件分别核对数组、行、标识和空数组。 */
    @Test void listAndTaskGroupsUseTheActualProfileScope() throws Exception {
        Path data=Files.writeString(directory.resolve("groups.jsonl"),"""
                {"task_id":"private-a","clarifications":["x","y"]}
                {"task_id":"private-a","clarifications":[]}
                {"task_id":"private-b","clarifications":["z"]}
                {"task_id":"private-c","clarifications":null}
                """);
        var full=DuckDataProfile.profile(data,"jsonl",4);
        assertEquals(2,full.path("reportVersion").asInt());
        assertEquals(3,full.at("/columns/0/distinct").asInt());
        assertEquals(2,full.at("/columns/0/groupSizeCounts/1").asInt());
        assertEquals(1,full.at("/columns/0/groupSizeCounts/2").asInt());
        assertEquals("private-a",full.at("/columns/0/localGroupRecords/0/value").asText());
        assertEquals(2,full.at("/columns/0/localGroupRecords/0/rows").asInt());
        assertEquals(0,full.at("/columns/0/groupsOutsideLocalDetail").asInt());
        assertEquals(3,full.at("/columns/1/list/elements").asInt());
        assertEquals(1,full.at("/columns/1/list/empty").asInt());
        assertEquals(2,full.at("/columns/1/list/maxLength").asInt());
        assertEquals(1,full.at("/columns/1/list/lengthCounts/0").asInt());
        var prefix=DuckDataProfile.profile(data,"jsonl",2);
        assertEquals("limited",prefix.path("status").asText());
        assertEquals(1,prefix.at("/columns/0/distinct").asInt());
        assertEquals(2,prefix.at("/columns/1/list/elements").asInt());
        assertFalse(ResearchEvidence.profile(full).toString().contains("private-a"));
    }

    @Test void jsonLinesReportsMixedPrimitiveTypes() throws Exception {
        Path data=Files.writeString(directory.resolve("input.jsonl"),"""
                {"task":7,"text":""}
                {"task":"manual","text":null}
                {"text":"🤖"}
                """);
        var report=DuckDataProfile.profile(data,"jsonl",10);
        assertEquals("JSON",report.at("/columns/0/type").asText());
        assertEquals(1,report.at("/columns/0/observedTypes/UBIGINT").asInt());
        assertEquals(1,report.at("/columns/0/observedTypes/VARCHAR").asInt());
        assertTrue(report.at("/columns/0/mixedTypes").asBoolean());
        assertEquals(1,report.at("/columns/0/nulls").asInt());
        assertEquals(1,report.at("/columns/1/text/maxLength").asInt());
    }

    @Test void parquetFromIndependentSqlFixture() throws Exception {
        Path data=directory.resolve("fixture.parquet");
        try (var conn=DriverManager.getConnection("jdbc:duckdb:"); var sql=conn.createStatement()) {
            sql.execute("COPY (SELECT 42::INTEGER AS value,[1,2] AS items UNION ALL SELECT NULL,[]) TO '"
                    +data+"' (FORMAT PARQUET)");
        }
        var report=DuckDataProfile.profile(data,"parquet",10);
        assertEquals("INTEGER",report.at("/columns/0/type").asText());
        assertEquals(1,report.at("/columns/0/nulls").asInt());
        assertEquals(42,report.at("/columns/0/numeric/mean").asDouble());
        assertEquals("INTEGER[]",report.at("/columns/1/type").asText());
    }

    @Test void parserAndFieldBudgetsFailClosed() throws Exception {
        Path malformed=Files.writeString(directory.resolve("bad.jsonl"),"{\"value\":1}\n{\"value\":\n");
        assertEquals("failed",DuckDataProfile.isolated(malformed,"jsonl").path("status").asText());
        Path wide=Files.writeString(directory.resolve("wide.csv"),
                String.join(",",java.util.stream.IntStream.rangeClosed(0,200).mapToObj(i -> "field_"+i).toList())
                        +"\n"+"1,".repeat(200)+"1\n");
        var result=DuckDataProfile.isolated(wide,"csv");
        assertEquals("failed",result.path("status").asText());
        assertTrue(result.path("error").asText().contains("字段数量"));
    }

    @Test void engineCannotReadOtherFilesOrReenableExternalAccess() throws Exception {
        Path data=Files.writeString(directory.resolve("input.csv"),"allowed\n1\n");
        Path forbidden=Files.writeString(directory.resolve("outside.csv"),"forbidden\n2\n");
        try (var db=DuckDataProfile.restricted(data); var sql=db.createStatement()) {
            try (var rows=sql.executeQuery("SELECT * FROM read_csv('"+data.toRealPath()+"')")) {
                assertTrue(rows.next()); assertEquals(1,rows.getInt(1));
            }
            assertThrows(SQLException.class,() -> sql.execute("SELECT * FROM read_csv('"+forbidden+"')"));
            assertThrows(SQLException.class,() -> sql.execute("SELECT * FROM sniff_csv('"+forbidden+"')"));
            assertThrows(SQLException.class,() -> sql.execute("SET enable_external_access=true"));
            assertThrows(SQLException.class,() -> sql.execute("LOAD httpfs"));
            assertThrows(SQLException.class,() -> sql.execute("COPY (SELECT 1) TO '"+directory.resolve("escaped.csv")+"'"));
        }
    }
}
