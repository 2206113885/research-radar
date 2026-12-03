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
            bytes[10]^=1;
            Files.write(path,bytes);
            assertFalse(store.detail(id,1).integrity().isBlank());
            assertThrows(IOException.class,()->store.page(id,1,1));
            assertThrows(IOException.class,()->store.fetch(id,1,s -> fail()));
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
            sql.execute("DROP TABLE paper_text_page,paper_fulltext");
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
}
