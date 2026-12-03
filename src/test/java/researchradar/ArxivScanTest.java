/* 固定 Atom 输入只使用回环来源。既检查命名空间和元数据，也测量真实请求的到达时刻。 */
package researchradar;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 每项扫描在独立目录里取锁，模拟的短页和重试仍须遵守三秒间隔。 */
class ArxivScanTest {
    @TempDir Path dir;

    /** 供解析、数据库与真实浏览器测试共用的公开合成输入。 */
    static String xml() throws IOException {
        try (var in = ArxivScanTest.class.getResourceAsStream("/arxiv/page.xml")) {
            return new String(java.util.Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 变换前缀不改变语义。可空 DOI、出版字段以及作者/类别顺序能逐项核对。 */
    @Test void atomMetadata() throws Exception {
        var p = ArxivAtom.parse(xml().replace("ax:", "other:").replace("xmlns:ax","xmlns:other")).papers().getFirst();
        assertEquals(1,ArxivAtom.parse(xml().replace("01234v1</id>","01234</id>")).papers().getFirst().version());
        assertEquals(List.of("A. Chen","B. Li"), p.authors());
        assertEquals(List.of("cs.AI","cs.HC"), p.categories());
        assertEquals("cs.AI",p.primaryCategory());
        assertNull(p.doi());
        assertNull(p.journal());
        assertEquals("Test generation & code review",p.title());
        assertTrue(p.summary().contains("\n"));
        assertEquals("https://arxiv.org/pdf/2612.01234v1",p.pdfUrl());
        var old = ArxivAtom.parse(xml().replace("2612.01234v1","cs/9901234v2")
                .replace("</entry>","<ax:doi>10.1000/demo</ax:doi><ax:journal_ref>Demo</ax:journal_ref></entry>")).papers().getFirst();
        assertEquals("cs/9901234",old.baseId());
        assertEquals(2,old.version());
        assertEquals("10.1000/demo",old.doi());
        assertEquals("Demo",old.journal());
    }

    /** 所有 DTD 在解析起点即被拒绝，即便仅声明普通内部文字；畸形 XML 和错误 feed 同样失败。 */
    @Test void rejectsUnsafeOrInvalidXml() throws Exception {
        for (var invalid : List.of("<feed>", "<!DOCTYPE feed>" + xml(),
                "<!DOCTYPE feed [<!ENTITY label 'sample'>]>" + xml(), xml().replace("/abs/","/api/errors/"),
                xml().replace("http://www.w3.org/2005/Atom","urn:wrong")))
            assertThrows(IOException.class, () -> ArxivAtom.parse(invalid));
    }

    /** 与其他进程共用的许可已被持有时，扫描应在发出任何请求前失败。 */
    @Test void refusesOverlappingScan() throws Exception {
        var lock = dir.resolve("lock");
        try (var channel = java.nio.channels.FileChannel.open(lock,java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.WRITE); var held = channel.lock()) {
            assertTrue(held.isValid());
            var scan = new ArxivScan(java.net.URI.create("http://127.0.0.1:1/query"),lock,dir.resolve("words"));
            var evidence = new ArxivScan.Evidence(UUID.randomUUID(),DataCiteFixtures.WINDOW);
            assertThrows(IOException.class,() -> scan.collect(DataCiteFixtures.WINDOW,evidence));
            assertTrue(evidence.requests.isEmpty());
        }
    }

    /** 正文超限时终止接收，不将截断内容误交给 XML 映射器。 */
    @Test void boundsAtomBody() throws Exception {
        var server = DataCiteFixtures.serve(e -> ZenodoClientTest.reply(e,200,"a".repeat(4 * 1024 * 1024 + 1)));
        try {
            var http = new MetadataHttpClient("arXiv",Duration.ofSeconds(5));
            var failure = assertThrows(IOException.class,() -> http.get(DataCiteFixtures.endpoint(server),"application/atom+xml"));
            assertTrue(failure.getMessage().contains("4 MiB"),failure::getMessage);
        } finally {server.stop(0);}
    }

    /** 首次 503 后重试首页，按实收数量翻第二页。本地过滤跨类无关记录，证据保留实收。 */
    @Test void throttlesRetriesAndFiltersPages() throws Exception {
        var times = new CopyOnWriteArrayList<Long>();
        var uris = new CopyOnWriteArrayList<String>();
        var server = DataCiteFixtures.serve(e -> {
            times.add(System.nanoTime());
            uris.add(e.getRequestURI().toString());
            var page = xml().replace(">1</o:totalResults>",">2</o:totalResults>");
            if (times.size() == 3) page = page.replace(">0</o:startIndex>",">1</o:startIndex>")
                    .replace("01234","01235").replace("Test generation &amp; code review","unrelated").replace("code review.","other.");
            ZenodoClientTest.reply(e, times.size() == 1 ? 503 : 200, page);
        });
        try {
            var window = DataCiteFixtures.WINDOW;
            var evidence = new ArxivScan.Evidence(UUID.randomUUID(), window);
            var scan = new ArxivScan(DataCiteFixtures.endpoint(server),dir.resolve("lock"),dir.resolve("keywords"));
            assertEquals(1,scan.collect(window,evidence).size());
            assertTrue(evidence.retryLog.contains("503"));
            assertEquals(2,evidence.valid);
            assertEquals(1,evidence.matched);
            assertEquals(3,times.size());
            for (int n=1;n<times.size();n++) assertTrue(times.get(n)-times.get(n-1)>=Duration.ofSeconds(3).toNanos());
            assertEquals(uris.getFirst(),uris.get(1));
            assertTrue(uris.get(2).endsWith("start=1"));
            assertEquals(2,evidence.pages.size());
        } finally { server.stop(0); }
    }
}
