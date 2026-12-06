/* 模型 8 与 Web JAR 真实回归。只用独立测试库、固定输入与临时运行目录。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 核对显式迁移、文件作用域、重分析追加和重启后的原报告。 */
class DataAnalysisIT extends WebJarTestServer {
    /** 已有非空关联边、事件和候选历史在事务升级后逐字相等。 */
    @Test void upgradesModelSevenWithoutChangingOldRowsAndRollsBackConflict() throws Exception {
        var previous=new CandidateHistoryStore(file).load();
        database.importHistory(previous);
        try (var sql=connection.createStatement()) {
            dropKnowledge();
            sql.execute("DROP TABLE scan_console_task,research_evaluation,data_profile,data_file,data_inspection");
            sql.execute("ALTER TABLE migration_state DROP CONSTRAINT migration_state_format_version_check");
            sql.execute("UPDATE migration_state SET format_version=7");
            sql.execute("ALTER TABLE migration_state ADD CHECK(format_version=7)");
            sql.execute("INSERT INTO relation_edge(fingerprint,source_key,evidence,extracted_at) VALUES "
                    +"(repeat('0',64),'candidate:0','{\"fixture\":\"unchanged\"}',now())");
            sql.execute("INSERT INTO relation_event VALUES "
                    +"('10000000-0000-0000-0000-000000000001','extract','candidate:0',NULL,now(),'{\"fixture\":7}')");
            var before=digest();
            assertEquals("P0047",assertThrows(java.sql.SQLException.class,() ->
                    new DataAnalysisStore(env).targets(RelationSources.Node.requested("candidate","0",0))).getSQLState());
            sql.execute("CREATE TABLE data_file(conflict integer)");
            assertThrows(java.sql.SQLException.class,database::upgrade);
            try (var result=sql.executeQuery("SELECT format_version,imported,to_regclass('data_inspection') FROM migration_state")) {
                assertTrue(result.next()); assertEquals(7,result.getInt(1)); assertTrue(result.getBoolean(2)); assertNull(result.getString(3));
            }
            sql.execute("DROP TABLE data_file");
            assertTrue(database.upgrade());
            assertFalse(database.upgrade());
            assertEquals(before,digest());
            assertEquals(previous,database.read());
        }
    }

    private Map<String,String> digest() throws Exception {
        var rows=new TreeMap<String,String>();
        try (var sql=connection.createStatement(); var names=sql.executeQuery("""
                SELECT tablename FROM pg_tables WHERE schemaname=current_schema()
                AND tablename NOT LIKE 'data_%' AND left(tablename,3)<>'kb_' AND tablename NOT IN ('migration_state','research_evaluation','scan_console_task')
                """); var values=connection.createStatement()) {
            while (names.next()) {
                String table=names.getString(1);
                try (var checksum=values.executeQuery("SELECT count(*)||':'||md5(coalesce(string_agg(t::text,'' ORDER BY t::text),'')) FROM "+table+" t")) {
                    assertTrue(checksum.next()); rows.put(table,checksum.getString(1));
                }
            }
        }
        return rows;
    }

    /** 实际 Web JAR 通过数据库找数据集，再启动独立 DuckDB JVM，后续可再次分析并稳定回读。 */
    @Test void importsAndProfilesInWebJarWithPersistentHistory() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load());
        importFixture(directory);
        start(0,true,true);
        String prefix="data-analysis/candidate/0";
        var initialView=get(prefix,200);
        int initial=initialView.at("/history/reports").size();
        assertEquals(0,initial);
        assertEquals("NONE",initialView.at("/history/analysisVersion").asText());
        var fixed=get(prefix+"?snapshot=0:0",200);
        assertEquals(1,fixed.at("/history/targets").size());
        assertEquals("0:0",fixed.at("/history/targets/0/snapshot").asText());
        get(prefix+"?snapshot=0:999",404);
        get(prefix+"?snapshot=0:0&observation=1",400);
        post(prefix+"/manifest/0/snapshot/0/999",404,true);
        post(prefix+"/manifest/0/snapshot/0/0",403,false);
        String traversed=encode("../fixture.csv");
        post(prefix+"/import/"+traversed,400,true);
        post(prefix+"/import/"+encode("fixture.csv"),403,false);
        String fileId=post(prefix+"/import/"+encode("fixture.csv"),202,true).path("id").asText();
        await(fileId);
        var stored=get(prefix+"/files/"+fileId,200);
        assertEquals("manual",stored.at("/data/acquisition").asText());
        assertEquals(64,stored.at("/data/sha256").asText().length());
        get("data-analysis/candidate/1/files/"+fileId,404);
        String first=post(prefix+"/analyze/"+fileId,202,true).path("id").asText();
        await(first);
        var report=get(prefix+"/reports/"+first,200);
        assertEquals("complete",report.at("/analysis/status").asText(),report.toString());
        assertEquals(5,report.at("/analysis/rows").asInt());
        assertEquals(1,report.at("/analysis/duplicateRows").asInt());
        assertEquals(2.5,report.at("/analysis/columns/1/numeric/mean").asDouble());
        String second=post(prefix+"/analyze/"+fileId,202,true).path("id").asText();
        await(second);
        assertNotEquals(first,second);
        var history=get(prefix,200).path("history");
        assertEquals(2,history.path("reports").size());
        assertEquals("UNKNOWN",history.path("analysisVersion").asText());
        assertEquals("UNKNOWN",history.path("reportVersions").path(first).asText());
        var markdown=client.send(HttpRequest.newBuilder(URI.create(base+prefix+"/reports/"+first+"?format=markdown")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200,markdown.statusCode());
        assertTrue(markdown.body().contains("# 数据集探索性分析报告"));
        assertTrue(markdown.body().contains(stored.at("/data/sha256").asText()));
        stopProcess(); start();
        assertEquals(report,get(prefix+"/reports/"+first,200));
    }

    private JsonNode post(String path,int status,boolean header) throws Exception {
        var request=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(5))
                .POST(HttpRequest.BodyPublishers.noBody());
        if (header) request.header("X-Radar-Scan","1");
        var response=client.send(request.build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(status,response.statusCode(),response.body());
        return HistoryDatabase.JSON.readTree(response.body());
    }

    private void await(String id) throws Exception {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        do {
            var job=get("data-analysis/jobs/"+id,200);
            if (!job.path("active").asBoolean()) { assertEquals("",job.path("failure").asText()); return; }
            Thread.sleep(100);
        } while (System.nanoTime()<deadline);
        fail("分析任务未结束");
    }

    /** 浏览器与 API 集成使用同一个已知数据集。 */
    static void importFixture(Path base) throws Exception {
        var mode=PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
        var root=Files.createDirectories(base.resolve("private/datasets"),mode);
        var imports=Files.createDirectory(root.resolve("import"),mode);
        Files.writeString(imports.resolve("fixture.csv"),DuckDataProfileTest.CSV);
    }
    private static String encode(String name) {
        return HexFormat.of().formatHex(name.getBytes(StandardCharsets.UTF_8));
    }
}
