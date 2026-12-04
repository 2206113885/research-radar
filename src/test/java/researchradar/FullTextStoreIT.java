/* 使用 PostgreSQL 真事务、真实回环 PDF 和独立解析 JVM 核对证据链及跨介质故障。 */
package researchradar;

import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 每项测试新建独立 schema，绝不写正式历史。 */
class FullTextStoreIT extends PostgresTestSchema {
    /** 为同一基础编号保存 v1、v2，保留两次运行证据。 */
    private void seed() throws Exception {
        var papers = new PaperStore(env);
        for (int version : List.of(1,2)) {
            var rows = ArxivAtom.parse(ArxivScanTest.xml().replace("v1","v"+version)).papers();
            papers.save(rows,new ArxivScan.Evidence(UUID.randomUUID(),DataCiteFixtures.WINDOW),Clock.systemUTC());
        }
    }

    /** 已建档的 v1 与 v2 独立；校验同大小篡改、缺失及关系键冲突，缓存命中零网络。 */
    @Test void checksIdentityCacheAndPages() throws Exception {
        seed();
        var calls=new AtomicInteger();
        var server=DataCiteFixtures.serve(e -> {});
        server.createContext("/pdf/2612.01234v1",e -> {calls.incrementAndGet(); PdfPipelineTest.pdf(e);});
        String id=PdfPipelineTest.paper().baseId();
        try {
            var cache=new PdfCache(directory.resolve("papers"),URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/pdf/"),
                    directory.resolve("lock"),Duration.ofSeconds(3),10000);
            var store=new FullTextStore(env,cache);
            assertThrows(NoSuchElementException.class,()->store.detail(id,3));
            store.fetch(id,1,s -> assertEquals("正在解析",s));
            var e=store.detail(id,1).evidence();
            assertEquals(4,e.extracted(),e.state());
            assertEquals(2,e.blank());
            assertEquals("Evidence on second page",store.page(id,1,2).text().strip());
            assertEquals(e.sha256(),store.page(id,1,3).sha256());
            assertTrue(store.page(id,1,3).blank());
            assertNull(store.detail(id,2).evidence());
            store.fetch(id,1,s -> fail());
            assertEquals(1,calls.get());
            try (var sql=connection.createStatement()) {
                assertThrows(SQLException.class,()->sql.execute("UPDATE paper_text_page SET sha256=repeat('1',64)"));
            }
            var path=cache.file(PdfPipelineTest.paper());
            var bytes=Files.readAllBytes(path);
            var source=store.analysisInput(id,1,"full",0,0);
            assertEquals(4,source.snapshot().pages().size());
            assertEquals(Map.of(2,store.page(id,1,2).text()),store.analysisInput(id,1,"full",2,2).snapshot().pages());
            assertThrows(IOException.class,()->store.analysisInput(id,1,"full",3,4));
            assertThrows(IOException.class,()->store.analysisInput(id,2,"full",0,0));
            bytes[10]^=1;
            Files.write(path,bytes);
            assertFalse(store.detail(id,1).integrity().isBlank());
            assertThrows(IOException.class,()->store.page(id,1,1));
            assertThrows(IOException.class,()->store.fetch(id,1,s -> fail()));
            assertThrows(IOException.class,()->store.analysisInput(id,1,"full",1,2));
            Files.delete(path);
            assertTrue(store.detail(id,1).integrity().contains("缺失"));
            assertEquals(1,calls.get());
            try (var files=Files.list(cache.directory)) { assertEquals(0,files.count()); }
            // 网络端没有 v2 资源，固定 404 留下失败证据而不会留下临时文件。
            store.fetch(id,2,s -> fail());
            assertTrue(store.detail(id,2).evidence().state().contains("404"));
            try (var files=Files.list(cache.directory)) { assertEquals(0,files.count()); }
        } finally { server.stop(0); }
    }

    /** 注入登记失败，使已发布文件成为孤立文件，确认下一轮不联网也不替换它。 */
    @Test void preservesOrphanAfterRollback() throws Exception {
        seed();
        var count = new AtomicInteger();
        var server = DataCiteFixtures.serve(e -> {});
        server.createContext("/pdf/", e -> { count.incrementAndGet(); PdfPipelineTest.pdf(e); });
        try (var ddl = connection.createStatement()) {
            var cache = new PdfCache(directory.resolve("papers"),
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/pdf/"),
                    directory.resolve("lock"),Duration.ofSeconds(3),10000);
            var store = new FullTextStore(env,cache);
            var paper = PdfPipelineTest.paper();
            ddl.execute("ALTER TABLE paper_fulltext ADD CHECK (version != 1)");
            assertThrows(SQLException.class, () -> store.fetch(paper.baseId(),1,stage -> {}));
            var digest = cache.hash(cache.file(paper));
            assertTrue(store.detail(paper.baseId(),1).integrity().contains("未登记"));
            assertThrows(IOException.class, () -> store.fetch(paper.baseId(),1,stage -> fail()));
            assertEquals(digest,cache.hash(cache.file(paper)));
            assertEquals(1,count.get());
            try (var files = Files.list(cache.directory)) { assertEquals(1,files.count()); }
        } finally { server.stop(0); }
    }

    /** 在填充历史的模型 3 副本升级，逐值复查全部候选、版本及事件。 */
    @Test void upgradesPopulatedModelThree() throws Exception {
        seed();
        database.importHistory(new CandidateHistoryStore(file).load());
        var history=database.read();
        var papers=new PaperStore(env);
        var runs=papers.recent();
        var full=new FullTextStore(env,new PdfCache());
        String id=PdfPipelineTest.paper().baseId();
        var old=full.detail(id,1).paper();
        try (var sql=connection.createStatement()) {
            dropKnowledge();
            sql.execute("DROP TABLE relation_event,relation_edge,resource_observation,resource_identity,resource_run,paper_analysis,paper_text_page,paper_fulltext");
            sql.execute("DROP TABLE scan_console_task,research_evaluation,data_profile,data_file,data_inspection");
            sql.execute("ALTER TABLE migration_state DROP CONSTRAINT migration_state_format_version_check");
            sql.execute("UPDATE migration_state SET format_version=3");
            sql.execute("ALTER TABLE migration_state ADD CHECK(format_version=3)");
            assertFalse(full.detail(id,1).supported());
            assertTrue(database.upgrade());
            assertFalse(database.upgrade());
            assertEquals(old,full.detail(id,1).paper());
            assertEquals(2,full.detail(id,2).paper().version());
            assertEquals(history,database.read());
            assertEquals(runs,papers.recent());
        }
    }
    /** 往已填充的模型 4 升级，比较版本、PDF、每页正文、候选和事件，并制造真实提交失败。 */
    @Test void upgradesFourAndPreservesAnalysisEvidence() throws Exception {
        seed();
        database.importHistory(new CandidateHistoryStore(file).load());
        var server=DataCiteFixtures.serve(x->{});
        server.createContext("/pdf/",PdfPipelineTest::pdf);
        String id=PdfPipelineTest.paper().baseId();
        try(var ddl=connection.createStatement()) {
            var store=new FullTextStore(env,new PdfCache(directory.resolve("cache"),URI.create("http://127.0.0.1:"
                    +server.getAddress().getPort()+"/pdf/"),directory.resolve("lock"),Duration.ofSeconds(3),10000));
            store.fetch(id,1,stage->{});
            dropKnowledge();
            ddl.execute("DROP TABLE relation_event,relation_edge,resource_observation,resource_identity,resource_run,paper_analysis");
            ddl.execute("DROP TABLE scan_console_task,research_evaluation,data_profile,data_file,data_inspection");
            ddl.execute("ALTER TABLE migration_state DROP CONSTRAINT migration_state_format_version_check");
            ddl.execute("UPDATE migration_state SET format_version=4");
            ddl.execute("ALTER TABLE migration_state ADD CHECK(format_version=4)");
            var history=new AnalysisHistory(env);
            assertThrows(SQLException.class,()->history.list(id,1,0));
            var before=store.analysisInput(id,1,"full",0,0);
            var other=store.detail(id,2);
            var datasets=database.read();
            var runs=new PaperStore(env).recent();
            assertTrue(database.upgrade());
            assertEquals(before,store.analysisInput(id,1,"full",0,0));assertEquals(other,store.detail(id,2));
            assertEquals(runs,new PaperStore(env).recent());assertEquals(datasets,database.read());
            LlmProvider provider=new LlmProvider() {
                public List<Model> models(String registration){return List.of(new Model("fixture","合成"));}
                public Choice selected(){return new Choice(ProviderId.CHATGPT,"fixture","fixture");}
                public Output infer(Choice choice,String instructions,String input) throws IOException {
                    var snapshot=PlanHttp.JSON.readValue(input,PaperAnalysis.Snapshot.class);
                    return new Output("fixture",PaperAnalysisTest.result(PaperAnalysis.source(snapshot)).toString(),Map.of());
                }
            };
            try(var jobs=new AnalysisJobs(provider,store,history)) {
                for(int i=0;i<2;i++) {
                    var t=jobs.start(id,1,"abstract",0,0,false,provider.selected().fingerprint()); awaitJob(jobs);
                    var report=history.report(t.id());
                    assertEquals("分析成功",report.entry().state());assertEquals("未报告",report.claims().getFirst().verification());
                    assertEquals(store.analysisInput(id,1,"abstract",0,0).input(),report.input());
                }
                assertTrue(history.list(id,2,0).isEmpty());assertEquals(2,history.list(id,1,0).size());
                ddl.execute("ALTER TABLE paper_analysis ADD CHECK(mode!='full' OR ended IS NULL)");
                var t=jobs.start(id,1,"full",1,2,false,provider.selected().fingerprint()); awaitJob(jobs);
                assertEquals("分析结果保存待确认",jobs.task().state());assertNull(history.report(t.id()).entry().ended());
                assertEquals(before.snapshot().pdf(),history.report(t.id()).pdf());
                ddl.execute("UPDATE paper_analysis SET input_hash=repeat('1',64) WHERE mode='full'");
                assertThrows(IOException.class,()->history.report(t.id()));
            }
        } finally {server.stop(0);}
    }
    /** 按旧版省略 provider 的 SQL 写入一条历史。核对两家新服务写入后，旧版原行逐字段一致。 */
    @Test void modelFiveReadsLegacyAndExplicitProviders() throws Exception {
        seed();
        String base=PdfPipelineTest.paper().baseId();
        var old=java.util.UUID.randomUUID();
        try(var insert=connection.prepareStatement("""
                INSERT INTO paper_analysis(id,base_id,version,mode,requested_model,template,started,state)
                VALUES(?,?,1,'abstract','same-model','research-report-1',now(),'结果待确认')
                """)) {
            insert.setObject(1,old); insert.setString(2,base); insert.executeUpdate();
        }
        var history=new AnalysisHistory(env);
        var before=history.report(old);
        assertEquals("ChatGPT",before.provider());
        for(var id:List.of(ProviderId.OPENAI,ProviderId.DEEPSEEK)) {
            var task=java.util.UUID.randomUUID();
            history.begin(task,base,1,"abstract",new LlmProvider.Choice(id,"fixture","same-model"));
            // 流内失败仍可能报告已计量的输入。保存失败状态和已知用量，引用清单保持为空。
            var usage=Map.of("input_tokens",23L);
            history.finish(task,"推理未完成",new LlmProvider.Output("failed-model","",usage),null);
            var report=history.report(task);
            assertEquals(id.label,report.provider()); assertEquals(id.label,report.entry().provider());
            assertEquals("failed-model",report.entry().actualModel()); assertEquals(usage,report.usage());
            assertTrue(report.claims().isEmpty());
        }
        assertEquals(3,history.list(base,1,0).size()); assertEquals(before,history.report(old));
    }
    /** 测试等待有明确截止时间，终态由任务自身发布。 */
    private static void awaitJob(AnalysisJobs jobs) throws Exception {
        long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(8);
        while(jobs.task().active() && System.nanoTime()<deadline) Thread.sleep(10);
        assertFalse(jobs.task().active());
    }
}
