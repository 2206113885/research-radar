/* 全文固定回归。真实回环 HTTP 与公开合成 PDF 覆盖传输、版本验证及物理页边界。 */
package researchradar;

import com.sun.net.httpserver.HttpExchange;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.time.Duration;
import java.util.List;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.encryption.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** 每个测试独占缓存和限速文件，无须访问平台或正式数据库。 */
class PdfPipelineTest {
    @TempDir Path directory;
    static final Path SAMPLE = Path.of("src/test/resources/arxiv/synthetic.pdf");
    /** 默认取固定 Atom 响应声明的准确版本。 */
    static ArxivPaper paper() throws IOException { return ArxivAtom.parse(ArxivScanTest.xml()).papers().getFirst(); }
    /** 二进制响应在调用线程写完并关闭。 */
    static void pdf(HttpExchange exchange) throws IOException {
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type","application/pdf");
            exchange.sendResponseHeaders(200,Files.size(SAMPLE));
            Files.copy(SAMPLE,exchange.getResponseBody());
        }
    }

    /** 前两页文本独立，后两页的图像和空白页不能虚构文字。 */
    @Test void extractsPhysicalPages() throws Exception {
        var result = PdfExtraction.isolated(SAMPLE,directory.resolve("result"));
        assertEquals(4,result.pages());
        assertEquals("部分页面无文字",result.state());
        assertEquals("Apache PDFBox 3.0.8",result.parser());
        assertEquals(List.of("Synthetic first page","Evidence on second page","",""),
                result.texts().stream().map(String::strip).toList());
    }

    /** 加密码与语法损坏分别产生有界状态及异常。 */
    @Test void distinguishesEncryptionAndCorruption() throws Exception {
        Path file = directory.resolve("locked.pdf");
        try (var d = Loader.loadPDF(SAMPLE.toFile())) {
            d.protect(new StandardProtectionPolicy("owner","reader",new AccessPermission()));
            d.save(file.toFile());
        }
        var locked = PdfExtraction.extract(file);
        assertEquals("已加密",locked.state());
        assertNull(locked.pages(),"无法打开的 PDF 不应声称有零页");
        Files.writeString(file,"%PDF-1.4\nbroken\n%%EOF");
        assertThrows(IOException.class,()->PdfExtraction.extract(file));
    }

    /** 整篇仅含图像与空白时保留页边界；超过页数预算则不产生任何正文。 */
    @Test void distinguishesNoTextAndPageLimit() throws Exception {
        var file = directory.resolve("limited.pdf");
        try (var d = Loader.loadPDF(SAMPLE.toFile())) {
            d.removePage(0);
            d.removePage(0);
            d.save(file.toFile());
            var imageOnly = PdfExtraction.extract(file);
            assertEquals("无可提取文字",imageOnly.state());
            assertEquals(2,imageOnly.texts().size());
            for (int i=2; i<201; i++) d.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            var large = directory.resolve("large.pdf");
            d.save(large.toFile());
            var limited = PdfExtraction.extract(large);
            assertEquals("页数超限",limited.state());
            assertEquals(201,limited.pages());
            assertTrue(limited.texts().isEmpty());
        }
    }

    /** 旧式身份只生成固定官方 URL 和一个文件名分量，任意域名或不符版本被拒绝。 */
    @Test void derivesOnlyVerifiedTargets() throws Exception {
        var cache = new PdfCache();
        var old = ArxivAtom.parse(ArxivScanTest.xml().replace("2612.01234v1","cs/9901234v2")).papers().getFirst();
        assertEquals("https://export.arxiv.org/pdf/cs/9901234v2",cache.target(old).toString());
        assertTrue(cache.file(old).getFileName().toString().matches("[a-f0-9]{64}\\.pdf"));
        for (String bad : List.of("http://example.invalid/file","https://arxiv.org/pdf/2612.01234v2",
                "https://arxiv.org/pdf/2612.77777v1")) {
            var p=ArxivAtom.parse(ArxivScanTest.xml().replace(paper().pdfUrl(),bad)).papers().getFirst();
            assertThrows(IOException.class,()->cache.target(p));
        }
    }

    /** 发送真实状态、媒体类型、分块超限、短正文和延迟尾块；断言第二次请求受冷却约束。 */
    @ParameterizedTest @ValueSource(strings={"403","429","302","media","html","limit","short","slow"})
    void rejectsInvalidHttp(String mode) throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var server = DataCiteFixtures.serve(e -> {});
        server.createContext("/pdf/",e -> {
            calls.incrementAndGet();
            try (e) {
                e.getResponseHeaders().set("Content-Type",mode.equals("media") ? "text/html" : "application/pdf");
                if (mode.equals("429")) e.getResponseHeaders().set("Retry-After","20");
                if (mode.equals("302")) e.getResponseHeaders().set("Location","/pdf/other");
                int status = Character.isDigit(mode.charAt(0)) ? Integer.parseInt(mode) : 200;
                e.sendResponseHeaders(status,mode.equals("short") ? 100 : 0);
                e.getResponseBody().write((mode.equals("limit") ? "a".repeat(101) : "<html>").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                e.getResponseBody().flush();
                if (mode.equals("slow")) {
                    try { Thread.sleep(3500); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
                }
            }
        });
        try {
            var cache = new PdfCache(directory,URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/pdf/"),
                    directory.resolve("lock"),Duration.ofMillis(650),100);
            long start=System.nanoTime();
            var failure = assertThrows(IOException.class,()->cache.download(paper(),directory.resolve("temp")));
            if (mode.equals("slow")) {
                assertTrue(Duration.ofNanos(System.nanoTime()-start).toMillis()<5500);
                assertTrue(failure.getMessage().contains("超时"),failure.toString());
            }
            if (mode.equals("429")) assertThrows(IOException.class,()->cache.download(paper(),directory.resolve("again")));
            assertEquals(1,calls.get());
        } finally { server.stop(0); }
    }
}
