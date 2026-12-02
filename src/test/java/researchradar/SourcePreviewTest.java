/* 双源集成测试：回环服务提供固定 JSON，独立 JVM 使用临时工作目录分派真实 CLI 参数。 */
package researchradar;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.DataCiteFixtures.WINDOW;

/** 既检查接口返回的字段，也从终端使用者的位置核对状态、配对、查询次数与磁盘副作用。 */
class SourcePreviewTest {
    /** 子 JVM 的启动目录，独立于 Maven 与正式历史。 */
    @TempDir Path directory;
    /** 每例使用单独的服务器和随机端口。 */
    private HttpServer server;
    /** HTTP 工作线程写入实际请求，测试线程按到达顺序读取。 */
    private final List<String> requests = new CopyOnWriteArrayList<>();
    /** 可指定某个端点失败，空串表示两端均返回固定样本。 */
    private volatile String failedPath = "";
    /** 专用于快照测试，由第一请求的处理器在返回响应前改写配置。 */
    private volatile boolean changeConfig;

    /** 两个路径分别表示两个平台，各自返回自己的响应布局。 */
    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/records", exchange -> serve(exchange, "zenodo"));
        server.createContext("/dois", exchange -> serve(exchange, "datacite"));
        server.start();
    }

    /** 释放回环服务，避免相邻测试共享端口或请求记录。 */
    @AfterEach
    void stop() {
        server.stop(0);
    }

    /** @param exchange 一次实际请求
     * @param source 要读取的固定资源名
     * @throws IOException 临时词表写入或回环传输失败 */
    private void serve(HttpExchange exchange, String source) throws IOException {
        var uri = exchange.getRequestURI();
        requests.add(URLDecoder.decode(uri.toString(), StandardCharsets.UTF_8));
        if (source.equals("zenodo") && changeConfig) {
            Files.writeString(directory.resolve("config/keywords.txt"), "新的关键词");
        }
        try (var input = getClass().getResourceAsStream("/preview/" + source + ".json")) {
            if (input == null) {
                throw new IOException("缺少固定样本：" + source);
            }
            ZenodoClientTest.reply(exchange, uri.getPath().equals(failedPath) ? 503 : 200,
                    new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /** @return 本例回环根地址，用相对路径区分两个平台 */
    private URI base() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** 同一变量类型读取两种实现，用独立的手写预期检查实际映射及方向。 */
    @Test
    void mapsBothPlatformsThroughTheSameContract() throws IOException {
        var timeout = Duration.ofSeconds(4);
        List<DatasetSource> sources = List.of(new ZenodoSource(new ZenodoClient(base().resolve("/records"), timeout)),
                new DataCiteSource(new DataCiteClient(base().resolve("/dois"), timeout)));
        for (DatasetSource source : sources) {
            var page = source.fetchFirstPage(List.of("code review"), WINDOW);
            assertEquals(4, page.received());
            assertEquals(3, page.candidates().size());
            assertTrue(page.hasNext());
            assertTrue(page.skipped().getFirst().startsWith("第 4 条"));
            var first = page.candidates().getFirst();
            assertEquals(source.channel(), first.channel());
            assertNull(first.landingPage());
            if (source.channel() == DatasetCandidate.Channel.ZENODO) {
                assertFalse(page.exact());
                assertEquals(8, page.total());
                assertEquals("001", first.recordId());
                assertEquals("10.99999/Version.A", first.doi());
                assertEquals(List.of("相同题名", "CODE REVIEW 实验"), first.titles());
                assertEquals(List.of(), first.descriptions());
                assertEquals(WINDOW.end(), first.created());
                assertEquals("Zenodo", first.repository());
                assertEquals("release-2", first.version());
                assertEquals("1", first.versionIndex());
                assertEquals("10.99999/family", first.conceptDoi());
                assertEquals(List.of(new DatasetCandidate.VersionRelation("isNewVersionOf", "10.99999/previous")),
                        first.relations());
                assertEquals(new PublicationDate("metadata.publication_date", "2020/2022-03",
                        PublicationDate.Precision.RANGE), first.publication());
                var second = page.candidates().get(1);
                assertEquals(List.of("第一段", "Code review 第二段"), second.descriptions());
                assertEquals(first.conceptDoi(), second.conceptDoi());
                assertFalse(DoiIdentity.same(first.doi(), second.doi()));
                assertTrue(second.relations().isEmpty());
                assertEquals(PublicationDate.Precision.UNRECOGNIZED, second.publication().precision());
                assertEquals(URI.create("https://zenodo.example/records/002"), second.landingPage());
                assertEquals("", page.candidates().getLast().doi());
            } else {
                assertTrue(page.exact());
                assertEquals(9, page.total());
                assertEquals("10.99999/version.a", first.recordId());
                assertEquals("10.99999/VERSION.A", first.doi());
                assertEquals("cern.zenodo", first.repository());
                assertEquals("v2", first.version());
                assertEquals(List.of("另一题名", "Code Review"), first.titles());
                assertEquals(List.of("第一段", "第二段"), first.descriptions());
                assertEquals(List.of(new DatasetCandidate.VersionRelation("IsVersionOf", "10.99999/family"),
                        new DatasetCandidate.VersionRelation("IsPreviousVersionOf", "10.99999/next")), first.relations());
                assertEquals("HasVersion", page.candidates().get(1).relations().getFirst().type());
                assertEquals(new PublicationDate("dates[Issued]", "2020-03", PublicationDate.Precision.MONTH),
                        first.publication());
                assertEquals("", page.candidates().getLast().repository());
                assertTrue(page.candidates().getLast().relations().isEmpty());
                assertTrue(page.skipped().getFirst().contains("attributes.doi"));
            }
        }
        assertEquals(2, requests.size());
    }

    /** 第一次请求中变更配置，第二个平台的线上参数和本地计数仍须来自启动快照。 */
    @Test
    void reusesWindowAndKeywordSnapshotAndShowsOnlyDirectPairs() throws Exception {
        Files.createDirectories(directory.resolve("config"));
        Files.writeString(directory.resolve("config/keywords.txt"), "code review");
        changeConfig = true;
        String report = run(0);
        assertEquals(2, requests.size());
        String query = "(\"code review\") AND created:[2026-11-25T00:00:00.123Z TO 2026-12-02T00:00:00.123Z]";
        assertEquals("/records?q=" + query + "&type=dataset&size=25&sort=mostrecent&page=1", requests.getFirst());
        assertEquals("/dois?query=" + query + "&resource-type-id=dataset&sort=-created&page[size]=25&page[number]=1",
                requests.getLast());
        assertTrue(report.contains("有效记录中关键词命中 2，缺 DOI 1"));
        assertTrue(report.contains("有效记录中关键词命中 1，缺 DOI 0"));
        assertTrue(report.contains("平台候选总数：至少 8") && report.contains("平台候选总数：9"));
        assertEquals(2, report.lines().filter(s -> s.equals("首页实收 4，有效 3，跳过 1")).count());
        assertEquals(2, report.lines().filter(s -> s.equals("下一页信号：有")).count());
        assertTrue(report.contains("Zenodo[001] 10.99999/Version.A = DataCite[10.99999/version.a] 10.99999/VERSION.A"));
        assertTrue(report.contains("两张首页中 DOI 相同的有效记录对数：1"));
        assertTrue(report.contains("2021-02-29（metadata.publication_date，无法可靠解释）"));
        assertTrue(Files.notExists(directory.resolve("data")));
    }

    /** 交替让首个或第二个来源失败。进程报告另一个来源的成功，退出码为 1，空目录仍为空。
     * @param path 本次故障端点 */
    @ParameterizedTest
    @ValueSource(strings = {"/records", "/dois"})
    void reportsPartialFailureAndKeepsDirectoryEmpty(String path) throws Exception {
        failedPath = path;
        String report = run(1);
        String failed = path.equals("/records") ? "Zenodo" : "DataCite";
        String success = path.equals("/records") ? "DataCite" : "Zenodo";
        assertTrue(report.contains(failed + " 查询失败：" + failed + " 返回 HTTP 503"));
        assertFalse(report.contains(failed + " 查询成功"));
        assertTrue(report.contains(success + " 查询成功"));
        assertTrue(report.contains("首页 DOI 对照不可用"));
        assertFalse(report.contains("有效记录对数："));
        assertEquals(2, requests.size());
        assertEquals(List.of(""), files());
    }

    /** 预置无法解析的历史、占用实际锁协议使用的文件锁，成功预览后检查全树和原始字节。 */
    @Test
    void leavesExistingHistoryLockAndDirectoryUntouched() throws Exception {
        var data = Files.createDirectory(directory.resolve("data"));
        var history = Files.write(data.resolve("datasets.properties"), new byte[]{-1, 0, 1});
        var lock = Files.writeString(data.resolve("datasets.properties.lock"), "锁文件试验值");
        var entries = files();
        var modified = Files.getLastModifiedTime(history);
        var lockTime = Files.getLastModifiedTime(lock);
        try (var channel = java.nio.channels.FileChannel.open(lock, java.nio.file.StandardOpenOption.WRITE);
             var held = channel.lock()) {
            assertTrue(held.isValid());
            run(0);
        }
        assertEquals(entries, files());
        assertEquals(modified, Files.getLastModifiedTime(history));
        assertEquals(lockTime, Files.getLastModifiedTime(lock));
        assertArrayEquals(new byte[]{-1, 0, 1}, Files.readAllBytes(history));
        assertEquals("锁文件试验值", Files.readString(lock));
    }

    /** 配置存在但没有有效词时，两个来源都不应收到请求。 */
    @Test
    void rejectsEmptyConfigBeforeEitherRequest() throws Exception {
        Files.createDirectories(directory.resolve("config"));
        Files.writeString(directory.resolve("config/keywords.txt"), "# 只有注释");
        var entries = files();
        assertTrue(run(1).contains("没有有效关键词"));
        assertTrue(requests.isEmpty());
        assertEquals(entries, files());
    }

    /** @return 包含根目录的相对路径清单，排序后可发现多余的临时文件或目录 */
    private List<String> files() throws IOException {
        try (var paths = Files.walk(directory)) {
            return paths.map(directory::relativize).map(Path::toString).sorted().toList();
        }
    }

    /** 子进程输出量由两个很小的固定首页限定，使用管道使启动目录不留下输出文件。
     * @param code 期望的操作系统退出码
     * @return 合并输出以核对来源状态
     * @throws Exception 启动或等待测试进程失败 */
    private String run(int code) throws Exception {
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", cp, getClass().getName(), base().toString()).directory(directory.toFile())
                .redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(12, TimeUnit.SECONDS));
            String report = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(code, process.exitValue(), report);
            return report;
        } finally {
            process.destroyForcibly();
        }
    }

    /** 子 JVM 仅替换端点和时钟，业务分派与正式启动一致。
     * @param args 本地 HTTP 根地址 */
    public static void main(String[] args) {
        var base = URI.create(args[0]);
        var timeout = Duration.ofSeconds(4);
        System.exit(Main.run(new String[]{"--preview-sources"}, new ZenodoClient(base.resolve("/records"), timeout),
                new DataCiteClient(base.resolve("/dois"), timeout), Clock.fixed(WINDOW.end(), ZoneOffset.UTC)));
    }
}
