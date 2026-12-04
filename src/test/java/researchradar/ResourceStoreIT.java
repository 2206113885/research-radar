/* 模型 6 集成测试。使用逐例随机 schema，直接核对事务结果与 Web 查询所用投影。 */
package researchradar;

import java.sql.SQLException;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 事务失败、改名及同一 SHA 的普通元数据变化均在真实 PostgreSQL 中验证。 */
class ResourceStoreIT extends PostgresTestSchema {
    private static final Clock CLOCK = Clock.fixed(ResourceScannerTest.WINDOW.end(),ZoneOffset.UTC);

    /** 构造已完整采集的一轮；一次命中生成一个候选。 */
    private ResourceScanner.Run batch(ResourceSource source, String field,String value) throws Exception {
        var run=new ResourceScanner.Run(UUID.randomUUID(),source,ResourceScannerTest.WINDOW);
        var raw=ResourceScannerTest.record(source,1);
        raw.put(field,value);
        var record=ResourceRecord.parse(source,raw);
        run.hits.put(record.stableId(),new ResourceScanner.Hit(record,Set.of("bench")));
        return run;
    }

    /** 数字 ID 归并改名，Hub 的提交与卡片变化分别留证；数据库列表支持筛选和空尾页。 */
    @Test void identityHistoryAndPaging() throws Exception {
        var store=new ResourceStore(env);
        var gh=ResourceSource.GITHUB_REPOSITORY;
        var hf=ResourceSource.HF_DATASET;
        var first=batch(gh,"full_name","org/first");
        store.save(first,CLOCK); assertEquals(1,first.fresh);
        var rename=batch(gh,"full_name","org/second");
        store.save(rename,CLOCK); assertEquals(1,rename.changed);
        var repeat=batch(gh,"full_name","org/second"); store.save(repeat,CLOCK); assertEquals(1,repeat.known);
        store.save(batch(hf,"sha","a"),CLOCK); store.save(batch(hf,"sha","b"),CLOCK);
        var hubs=store.list(hf.name(),"BENCH",true,0,1);
        assertEquals(1,hubs.total());
        assertTrue(store.detail(hubs.items().getFirst().id(),0).get("history").toString().contains("数据内容待核实"));
        var rows=store.list(gh.name(),"second",false,0,10);
        assertEquals(1,rows.total()); assertEquals("org/second",rows.items().getFirst().path());
        assertTrue(store.detail(rows.items().getFirst().id(),0).get("history").toString().contains("仓库路径变化"));
        assertTrue(store.list("","",false,2,1).items().isEmpty());
        assertEquals(0,store.list("","%",true,0,10).total());
    }

    /** 观察行约束失败时，同一事务的新身份和事件均回滚；另一来源的已提交结果保持可读。 */
    @Test void sourceRollback() throws Exception {
        var store=new ResourceStore(env);
        store.save(batch(ResourceSource.HF_DATASET,"sha","a"),CLOCK);
        try(var ddl=connection.createStatement()) {
            ddl.execute("ALTER TABLE resource_observation ADD CHECK(resource_id=1)");
            assertThrows(SQLException.class,()->store.save(batch(ResourceSource.GITHUB_REPOSITORY,"name","a"),CLOCK));
        }
        assertEquals(1,store.list("","",false,0,10).total()); assertEquals(1,store.recent().size());
    }

    /** 在已有导入历史的模型 5 上显式升级，验证旧库可读、失败升级完整回滚及重复升级幂等。 */
    @Test void explicitFiveToSix() throws Exception {
        var history=new CandidateHistoryStore(file).load();
        database.importHistory(history);
        try(var ddl=connection.createStatement()) {
            dropKnowledge();
            ddl.execute("DROP TABLE relation_event,relation_edge,resource_observation,resource_identity,resource_run");
            ddl.execute("DROP TABLE scan_console_task,research_evaluation,data_profile,data_file,data_inspection");
            ddl.execute("ALTER TABLE migration_state DROP CONSTRAINT migration_state_format_version_check");
            ddl.execute("UPDATE migration_state SET format_version=5");
            ddl.execute("ALTER TABLE migration_state ADD CHECK(format_version=5)");
            assertThrows(SQLException.class,new ResourceStore(env)::ready);
            assertEquals(history,database.read());
            // 使用模型 5 的业务入口写论文和旧分析，附上非空的合成 PDF 页及运行简报。
            var papers = new PaperStore(env);
            var paper = PdfPipelineTest.paper();
            papers.save(List.of(paper),new ArxivScan.Evidence(UUID.randomUUID(),ResourceScannerTest.WINDOW),CLOCK);
            var analyses = new AnalysisHistory(env);
            var task = UUID.randomUUID();
            analyses.begin(task,paper.baseId(),paper.version(),"abstract",new LlmProvider.Choice(ProviderId.CHATGPT,"fixture","fixture"));
            analyses.finish(task,"合成终态",new LlmProvider.Output("fixture","",Map.of("input_tokens",2L)),null);
            try (var pdf = connection.prepareStatement("INSERT INTO paper_fulltext VALUES (?,?,repeat('a',64),'{}')");
                 var page = connection.prepareStatement("INSERT INTO paper_text_page VALUES (?,?,repeat('a',64),1,'合成正文')")) {
                for (var insert : List.of(pdf,page)) {
                    insert.setString(1,paper.baseId()); insert.setInt(2,paper.version()); insert.executeUpdate();
                }
            }
            ddl.execute("INSERT INTO scan_run(run_id,event,markdown) VALUES ('fixture-run','{}','合成简报')");
            var before = oldRows();
            var analysis = analyses.report(task);
            ddl.execute("CREATE TABLE resource_observation(collision integer)");
            assertThrows(SQLException.class,database::upgrade);
            try(var r=ddl.executeQuery("SELECT format_version,to_regclass('resource_run') FROM migration_state")) {
                assertTrue(r.next()); assertEquals(5,r.getInt(1)); assertNull(r.getObject(2));
            }
            ddl.execute("DROP TABLE resource_observation");
            assertTrue(database.upgrade()); assertFalse(database.upgrade()); assertEquals(history,database.read());
            assertEquals(before,oldRows()); assertEquals(analysis,analyses.report(task));
        }
    }

    /** 按整行 JSON 及确定次序比较旧表，包含 PDF 哈希、页文本、分析用量和简报原文。 */
    private Map<String,String> oldRows() throws SQLException {
        var values = new LinkedHashMap<String,String>();
        try (var query = connection.createStatement()) {
            for (String table : List.of("paper","paper_version","paper_fulltext","paper_text_page","paper_analysis","paper_run","scan_run")) {
                try (var rows = query.executeQuery("SELECT jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)::text) FROM "+table+" t")) {
                    rows.next(); values.put(table,rows.getString(1));
                }
            }
        }
        return values;
    }
}
