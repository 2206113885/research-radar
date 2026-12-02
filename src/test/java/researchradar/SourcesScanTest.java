/* 多页命令集成测试：随机回环端口回答固定编号页，子进程的工作目录和时钟独立可控。 */
package researchradar;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.DataCiteFixtures.JSON;

/** 从 Main 分派到真实客户端再返回控制台，对照请求、批次计数、组成员及落盘副作用。 */
class SourcesScanTest {
    /** 本次子 JVM 的空工作目录。 */
    @TempDir Path directory;
    /** 两种平台协议由不同路径分派，未登记页返回 503。 */
    private HttpServer server;
    /** 测试线程写入，HTTP 线程按路径和请求中的编号读取固定响应。 */
    private final Map<String, String> replies = new ConcurrentHashMap<>();
    /** 捕获实际 URI，包含可信端点、查询窗口、排序、页号与容量。 */
    private final List<URI> requests = new CopyOnWriteArrayList<>();
    /** 为快照用例允许服务端在首个请求时替换词表。 */
    private volatile boolean replaceKeywords;

    /** 在中断用例中等待测试线程放行，服务器发来的首个信号用于精确安排中断。 */
    private final java.util.concurrent.CountDownLatch arrived = new java.util.concurrent.CountDownLatch(1);
    private final java.util.concurrent.CountDownLatch resume = new java.util.concurrent.CountDownLatch(1);
    private volatile boolean holdFirst;

    /** 指定一张页只在第一次请求时返回 503。 */
    private volatile String failOnce = "";

    /** 给两端预置合法空首页，具体用例按需替换其中一端或两端。 */
    @BeforeEach
    void start() throws IOException {
        replies.put("/records1", ZenodoFixtures.response());
        replies.put("/dois1", dataPage(1, 0, 0, 0).toString());
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            var uri = exchange.getRequestURI();
            requests.add(uri);
            if (holdFirst) {
                arrived.countDown();
                try {
                    resume.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            if (requests.size() == 1 && replaceKeywords) {
                Files.writeString(directory.resolve("config/keywords.txt"), "replacement");
            }
            // 两个客户端均把本地页号放在最后；下方测试逐项断言完整的请求参数。
            String query = uri.getQuery();
            String page = uri.getPath() + query.substring(query.lastIndexOf('=') + 1);
            String body = replies.get(page);
            if (page.equals(failOnce)) {
                failOnce = "";
                body = null;
            }
            ZenodoClientTest.reply(exchange, body == null ? 503 : 200, body == null ? "" : body);
        });
        server.start();
    }

    /** 每个用例独享一个端口，结束时立即释放。 */
    @AfterEach
    void stop() {
        server.stop(0);
    }

    /** @param number 响应声明的页号
     * @param first 首个合成 DOI 的尾号
     * @param count 行数
     * @param total 平台全查询计数
     * @return 可修改的固定响应树 */
    private ObjectNode dataPage(int number, int first, int count, int total) {
        var root = JSON.createObjectNode();
        root.putObject("meta").put("page", number).put("total", total);
        var data = root.putArray("data");
        for (int i = 0; i < count; i++) {
            var attrs = data.addObject().put("id", "10.987/test." + (first + i)).put("type", "dois")
                    .putObject("attributes");
            attrs.put("created", "2026-11-30T10:00:00Z").putObject("types").put("resourceTypeGeneral", "Dataset");
            attrs.putArray("titles").addObject().put("title", "索引标题");
        }
        return root;
    }

    /** 两端各翻一页。故意在 next 中改路径并省略 sort，首请求时替换词表。
     * 已存在的损坏历史和占用中的锁可检验命令全程只读。 */
    @Test
    void scansTwoSourcesInOneWindowAndKeepsEvidence() throws Exception {
        var config = Files.createDirectory(directory.resolve("config")).resolve("keywords.txt");
        Files.writeString(config, "software engineering\n样本");
        replaceKeywords = true;
        var data = Files.createDirectory(directory.resolve("data"));
        var history = Files.write(data.resolve("datasets.properties"), new byte[]{-1, 0, 2});
        var lock = Files.writeString(data.resolve("datasets.properties.lock"), "已有锁");
        var historyTime = Files.getLastModifiedTime(history);
        var lockTime = Files.getLastModifiedTime(lock);
        var before = entries();

        var first = ZenodoFixtures.numberedPage(1, 2, 4, "/unused?page=2");
        var a = (ObjectNode) first.at("/hits/hits/0");
        a.put("doi", "10.987/Test.1").put("conceptdoi", "10.987/test.0");
        ((ObjectNode) first.at("/hits/hits/1")).put("doi", "10.987/test.2").put("conceptdoi", "10.987/test.0");
        var second = ZenodoFixtures.numberedPage(2, 2, 4, null);
        // 同一来源 ID 2 声称另一自身 DOI；ID 3 缺 DOI。均须保留。
        ((ObjectNode) second.at("/hits/hits/0")).put("doi", "10.987/conflict");
        replies.put("/records1", first.toString());
        replies.put("/records2", second.toString());
        var dc = dataPage(1, 0, 2, 3);
        ((ObjectNode) dc.at("/data/0/attributes")).putArray("relatedIdentifiers").addObject()
                .put("relatedIdentifierType", "DOI").put("relationType", "HasVersion")
                .put("relatedIdentifier", "10.987/test.1");
        dc.putObject("links").put("next", "/unused?page%5Bnumber%5D=2");
        replies.put("/dois1", dc.toString());
        var last = dataPage(2, 3, 1, 3);
        ((ObjectNode) last.at("/data/0")).remove("attributes");
        replies.put("/dois2", last.toString());

        String report;
        try (var channel = java.nio.channels.FileChannel.open(lock, java.nio.file.StandardOpenOption.WRITE);
             var held = channel.lock()) {
            assertTrue(held.isValid());
            report = run(0);
        }
        String q = "(\"software engineering\" OR \"样本\") AND created:[2026-11-25T00:00:00.123Z TO 2026-12-02T00:00:00.123Z]";
        assertEquals(List.of("/records?q=" + q + "&type=dataset&size=25&sort=mostrecent&page=1",
                "/records?q=" + q + "&type=dataset&size=25&sort=mostrecent&page=2",
                "/dois?query=" + q + "&resource-type-id=dataset&sort=-created&disable-facets=true&page[size]=25&page[number]=1",
                "/dois?query=" + q + "&resource-type-id=dataset&sort=-created&disable-facets=true&page[size]=25&page[number]=2"),
                requests.stream().map(uri -> uri.getPath() + "?" + uri.getQuery()).toList());
        contains(report, "Zenodo 查询成功：请求 2 页，平台总数 4，实收 4，有效 4，跳过 0，命中记录 4",
                "DataCite 查询成功：请求 2 页，平台总数 3，实收 3，有效 2，跳过 1，命中记录 0",
                "第 2 页第 1 条", "身份组 10.987/Test.1 | 推荐 | 2 条发现",
                "DataCite[10.987/test.1] 自身 DOI 10.987/test.1 | 索引标题 | 命中 无",
                "身份组 10.987/test.2 | 推荐", "身份组 10.987/test.0 | 未命中",
                "同概念的不同版本：10.987/test.0 → [10.987/test.1, 10.987/test.2]",
                "HasVersion → 10.987/test.1", "概念 DOI [10.987/test.0]", "身份冲突：Zenodo[2]",
                "命中记录 4，逐词命中次数 8", "自身 DOI 身份组 4，跨来源重复组 1，缺 DOI 保守身份组 1，推荐候选组 4");
        assertEquals(before, entries());
        assertEquals(historyTime, Files.getLastModifiedTime(history));
        assertEquals(lockTime, Files.getLastModifiedTime(lock));
        assertArrayEquals(new byte[]{-1, 0, 2}, Files.readAllBytes(history));
        assertEquals("已有锁", Files.readString(lock));
    }

    /** 在第二页引入 HTTP、解析、页号、重放或计数矛盾。另一来源的结果仍可见，
     * DataCite 的第一张有效页始终不进入最终分组。
     * @param fault 后页故障种类 */
    @ParameterizedTest
    @ValueSource(strings = {"HTTP", "JSON", "meta.page", "重复页面", "空页", "跳页", "双页号", "容量", "总数"})
    void excludesFailedBatch(String fault) throws Exception {
        var first = dataPage(1, 1, 2, 3);
        replies.put("/dois1", first.toString());
        replies.put("/records1", ZenodoFixtures.numberedPage(1, 1, 1, null).toString());
        var second = dataPage(2, 3, 1, 3);
        switch (fault) {
            case "JSON" -> replies.put("/dois2", "{");
            case "meta.page" -> replies.put("/dois2", dataPage(1, 3, 1, 3).toString());
            case "重复页面" -> replies.put("/dois2", dataPage(2, 1, 2, 3).toString());
            case "空页" -> replies.put("/dois2", dataPage(2, 3, 0, 3).toString());
            case "容量" -> replies.put("/dois2", dataPage(2, 3, 26, 60).toString());
            case "总数" -> replies.put("/dois2", dataPage(2, 3, 2, 1).toString());
            case "跳页", "双页号" -> {
                String link = fault.equals("跳页") ? "?page[number]=4" : "?page[number]=3&page[number]=3";
                second.putObject("links").put("next", link);
                replies.put("/dois2", second.toString());
            }
            case "HTTP" -> { /* 未登记的第二页返回 503。 */ }
            default -> throw new AssertionError(fault);
        }
        // 确认每条异常走到预期检查，避免所有失败都被同一个无关异常掩盖。
        String reason = switch (fault) {
            case "HTTP" -> "503";
            case "JSON" -> "JSON 无效";
            case "跳页" -> "预期第 3 页";
            case "双页号" -> "唯一的正整数";
            case "容量", "总数" -> "页容量、meta.total";
            default -> fault;
        };
        var report = run(1);
        contains(report, reason, "DataCite 查询失败：第 2 页", "已核验页实收 2，有效 2，跳过 0，命中记录 0", "成功来源 1/2，预览不完整",
                "自身 DOI 身份组 0，跨来源重复组 0，缺 DOI 保守身份组 1");
        assertFalse(report.contains("身份组 10.987/test.1"));
        assertEquals(fault.equals("HTTP") ? 4 : 3, requests.size());
        assertEquals(List.of(""), entries());
    }

    /** 第二十页恰好自然结束与预算后仍有候选分别验证；首页实际接收 25 条。
     * @param limited 是否还需要第二十一页 */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void respectsIndependentBudget(boolean limited) throws Exception {
        int total = limited ? 45 : 44;
        replies.put("/dois1", dataPage(1, 1, 25, total).toString());
        for (int page = 2; page <= 20; page++) {
            replies.put("/dois" + page, dataPage(page, 24 + page, 1, total).toString());
        }
        var report = run(0);
        contains(report, "DataCite 查询成功：请求 20 页，平台总数 " + total + "，实收 44",
                limited ? "有限覆盖（请求预算截断）" : "完整分页（按返回信号自然结束）");
        assertEquals(21, requests.size());
    }

    /** 第二页首次 503 后成功，验证 URI 逐字相同、只追加一次且批次计数可与服务端核对。 */
    @Test
    void appendsRetriedPageOnce() throws Exception {
        replies.put("/dois1", dataPage(1, 1, 1, 2).toString());
        replies.put("/dois2", dataPage(2, 2, 1, 2).toString());
        failOnce = "/dois2";
        contains(run(0), "逻辑请求页数 2，应用层尝试 3，重试 1", "平台总数 2，实收 2，有效 2",
                "自身 DOI 身份组 2");
        assertEquals(4, requests.size());
        assertEquals(requests.get(2), requests.get(3));
        assertEquals(List.of(""), entries());
    }

    /** Zenodo 最后一个允许的请求上已见十个 ID，同时仍有 next；预算停止且分母证据冲突。 */
    @Test
    void flagsContradictoryCoverageAtPageLimit() throws Exception {
        for (int page = 1; page <= 10; page++) {
            replies.put("/records" + page, ZenodoFixtures.numberedPage(page, 1, 10, "?page=" + (page + 1)).toString());
        }
        String report = run(0);
        contains(report, "逻辑请求页数 10，应用层尝试 10，重试 0", "有限覆盖（请求预算截断）",
                "未知（分页证据冲突）", "无法核实（分页证据冲突：不同 ID 数已达精确总数，仍有 next）");
        assertFalse(report.contains("10/10（100.0%）"));
        assertEquals(11, requests.size());
    }

    /** 使用两个实际适配器；首个 GET 正在等待响应头时中断命令线程，第二来源应收到零个请求。 */
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void interruptStopsBothTheRetryAndFollowingSource(boolean save) throws Exception {
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        var timeout = Duration.ofSeconds(3);
        var command = new SourcesScanCommand(new ZenodoSource(new ZenodoClient(base.resolve("/records"), timeout)),
                new DataCiteSource(new DataCiteClient(base.resolve("/dois"), timeout)), directory.resolve("keywords"));
        var bytes = new java.io.ByteArrayOutputStream();
        var out = new java.io.PrintStream(bytes, true, StandardCharsets.UTF_8);
        var interrupted = new java.util.concurrent.atomic.AtomicBoolean();
        var result = new java.util.concurrent.atomic.AtomicInteger(-1);
        var target = directory.resolve("history-v2.json");
        byte[] before = {1, 2, 3};
        Files.write(target, before);
        holdFirst = true;
        var thread = Thread.ofPlatform().start(() -> {
            result.set(command.run(save ? new CandidateHistoryStore(target) : null, directory,
                    save ? "--scan-sources" : "--scan-sources-preview",
                    Clock.fixed(DataCiteFixtures.WINDOW.end(), ZoneOffset.UTC), out, out));
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        try {
            assertTrue(arrived.await(3, TimeUnit.SECONDS));
            thread.interrupt();
            assertTrue(thread.join(Duration.ofSeconds(3)));
            assertTrue(interrupted.get());
            assertArrayEquals(before, Files.readAllBytes(target));
            assertFalse(Files.exists(target.resolveSibling("history-v2.json.lock")));
            assertEquals(1, result.get());
            assertEquals(1, requests.size());
            contains(bytes.toString(StandardCharsets.UTF_8), "停止后续来源采集", "逻辑请求页数 1，应用层尝试 1，重试 0");
        } finally {
            resume.countDown();
        }
    }

    /** 第二页报告较小的总数时记录两个精确值，可以自然停页，不能声称 100% 覆盖。 */
    @Test
    void exposesDriftingDenominator() throws Exception {
        replies.put("/dois1", dataPage(1, 1, 2, 4).toString());
        replies.put("/dois2", dataPage(2, 3, 1, 3).toString());
        contains(run(0), "各页精确值 [4, 3]", "自然分页结束，候选覆盖无法核实", "自身 DOI 身份组 3");
    }

    /** 缺 DOI 的同 ID 两次发现同组；补报 DOI 后保留单独的 DOI 组并指出证据变化。 */
    @Test
    void preservesRepeatedLocalDiscoveriesAndMissingDoiConflict() throws Exception {
        var page = ZenodoFixtures.numberedPage(1, 3, 3, null);
        ((ObjectNode) page.at("/hits/hits/1")).put("id", 1);
        ((ObjectNode) page.at("/hits/hits/2")).put("id", 1).put("doi", "10.987/Ä");
        replies.put("/records1", page.toString());
        contains(run(0), "身份组 Zenodo[1] | 推荐 | 2 条发现", "身份组 10.987/Ä | 推荐 | 1 条发现",
                "身份冲突：Zenodo[1] 对应 [缺 DOI, 10.987/Ä]", "自身 DOI 身份组 1，跨来源重复组 0，缺 DOI 保守身份组 1");
    }

    /** 两个页的无效行按相反顺序出现，DOI 还改变 ASCII 大小写；即使零有效候选也能识别重放。 */
    @Test
    void detectsReorderedRejectedRows() throws Exception {
        var first = dataPage(1, 1, 2, 3);
        ((ObjectNode) first.at("/data/0")).remove("attributes");
        ((ObjectNode) first.at("/data/1")).remove("attributes");
        var second = first.deepCopy();
        ((ObjectNode) second.at("/meta")).put("page", 2);
        ((ObjectNode) second.at("/data/0")).put("id", "10.987/TEST.2");
        ((ObjectNode) second.at("/data/1")).put("id", "10.987/TEST.1");
        replies.put("/dois1", first.toString());
        replies.put("/dois2", second.toString());
        contains(run(1), "DataCite 查询失败：第 2 页：重复页面", "已核验页实收 2，有效 0，跳过 2");
    }

    /** 第一个来源后页 503 仍须查询第二个来源。 */
    @Test
    void continuesAfterFirstSourceFails() throws Exception {
        replies.put("/records1", ZenodoFixtures.numberedPage(1, 1, 2, null).toString());
        replies.put("/dois1", dataPage(1, 1, 1, 1).toString());
        contains(run(1), "Zenodo 查询失败：第 2 页", "已核验页实收 1，有效 1，跳过 0，命中记录 1", "成功来源 1/2", "自身 DOI 身份组 1，跨来源重复组 0，缺 DOI 保守身份组 0");
        assertEquals(4, requests.size());
    }

    /** @param text 报告全文
     * @param fragments 每段独立期望，缺失时输出实际报告 */
    private static void contains(String text, String... fragments) {
        for (String fragment : fragments) {
            assertTrue(text.contains(fragment), () -> fragment + "\n" + text);
        }
    }

    /** @return 含目录本身的全树名字，有额外临时文件也会被发现 */
    private List<String> entries() throws IOException {
        try (var paths = Files.walk(directory)) {
            return paths.map(directory::relativize).map(Path::toString).sorted().toList();
        }
    }

    /** 固定截止点仅由新命令读取。用窗口以外创建的合成数据检验请求与解析使用同一覆盖值。 */
    @Test
    void replaysExplicitWindow() throws Exception {
        replies.put("/dois1", dataPage(1, 1, 1, 1).toString());
        var end = "2025-10-01T12:00:00Z";
        contains(run(0, end), "2025-09-24T12:00:00Z 至 " + end, "实收 1，有效 0，跳过 1");
        assertTrue(requests.stream().allMatch(uri -> uri.getQuery().contains(end)));
    }

    /** 无效固定截止时间在首次 GET 之前返回配置错误。 */
    @Test
    void rejectsInvalidReplayWindow() throws Exception {
        contains(run(1, "invalid"), "窗口截止时间无效");
        assertTrue(requests.isEmpty());
    }

    /** 在两个独立 JVM 中扫描同一组固定响应；再用第三个列表进程逐项核对历史。
     * DataCite 的未命中成员与 Zenodo 推荐组共用 DOI，另一个未命中 DOI 不应落盘。 */
    @Test
    void commitsThenDeduplicatesInFreshProcesses() throws Exception {
        var page = ZenodoFixtures.numberedPage(1, 1, 1, null);
        ((ObjectNode) page.at("/hits/hits/0")).put("doi", "10.987/TEST.1");
        replies.put("/records1", page.toString());
        replies.put("/dois1", dataPage(1, 1, 2, 2).toString());
        String cutoff = DataCiteFixtures.WINDOW.end().toString();
        contains(command(0, cutoff, "--scan-sources", 1), "新增 1，历史重复 0，证据变化 0，候选总数 1");
        contains(command(0, cutoff, "--scan-sources", 2), "新增 0，历史重复 1，证据变化 0，候选总数 1");
        var report = command(0, null, "--list-candidates", 3);
        contains(report, "候选 10.987/test.1", "来源 Zenodo[1]", "来源 DataCite[10.987/test.1]",
                "首次发现 1970-01-01T00:00:01Z", "最近发现 1970-01-01T00:00:02Z", "候选总数 1，旧记录 0");
        var store = new CandidateHistoryStore(directory.resolve("data/history-v2.json"));
        assertTrue(store.load().candidates().getFirst().sources().stream()
                .allMatch(e -> e.snapshots().size() == 1 && e.periods().size() == 1));
        assertEquals(4, requests.size());
        var before = Files.readAllBytes(store.file());
        contains(run(0), "尚未比较历史");
        assertArrayEquals(before, Files.readAllBytes(store.file()));
        replies.put("/dois1", "{");
        contains(command(1, cutoff, "--scan-sources", 4), "仅展示只读结果", "成功来源 1/2");
        assertArrayEquals(before, Files.readAllBytes(store.file()));
    }

    /** 达到最后允许页时有 next，保存已取得的推荐身份且明确标记有限覆盖。 */
    @Test
    void commitsLimitedCoverage() throws Exception {
        for (int page = 1; page <= 10; page++) {
            replies.put("/records" + page, ZenodoFixtures.numberedPage(page, 1, 11, "?page=" + (page + 1)).toString());
        }
        contains(command(0, DataCiteFixtures.WINDOW.end().toString(), "--scan-sources", 1),
                "有限覆盖（请求预算截断）", "新增 10，历史重复 0，证据变化 0，候选总数 10");
        contains(Files.readString(artifacts("reports").getFirst()), "有限覆盖（请求预算截断）", "10/11");
        var log = JSON.readTree(artifacts("runs").getFirst().toFile());
        assertEquals("有限覆盖（请求预算截断）", log.at("/sources/Zenodo/coverage/status").asText());
    }

    /** 父进程持有 JSON 锁，子 JVM 的保存须失败，释放后重试可见两个来源身份。 */
    @Test
    void competingProcessMustRetryAfterUnlock() throws Exception {
        replies.put("/records1", ZenodoFixtures.numberedPage(1, 1, 1, null).toString());
        String end = DataCiteFixtures.WINDOW.end().toString();
        command(0, end, "--scan-sources", 1);
        var path = directory.resolve("data/history-v2.json");
        byte[] before = Files.readAllBytes(path);
        replies.put("/records1", ZenodoFixtures.numberedPage(2, 1, 1, null).toString());
        try (var channel = java.nio.channels.FileChannel.open(path.resolveSibling("history-v2.json.lock"),
                java.nio.file.StandardOpenOption.WRITE); var held = channel.lock()) {
            assertTrue(held.isValid());
            var failed = command(1, end, "--scan-sources", 2);
            contains(failed, "正在保存");
            assertFalse(failed.contains("历史提交成功"));
            assertArrayEquals(before, Files.readAllBytes(path));
        }
        contains(command(0, end, "--scan-sources", 3), "新增 1，历史重复 0，证据变化 0，候选总数 2");
    }

    /** @param folder 临时工作目录中的产物子目录
     * @return 已发布文件的排序清单；从未发布时为空 */
    private List<Path> artifacts(String folder) throws IOException {
        Path path = directory.resolve("data").resolve(folder);
        if (!Files.isDirectory(path)) return List.of();
        try (var files = Files.list(path)) { return files.sorted().toList(); }
    }

    /** 先保存同一固定响应两次，再用同一时钟重跑，直接读取三份 Markdown 和 JSON。 */
    @Test void dailyBriefsDoNotOverwriteEvenAtSameInstant() throws Exception {
        String end = DataCiteFixtures.WINDOW.end().toString();
        var page = ZenodoFixtures.numberedPage(1, 1, 1, null);
        ((ObjectNode) page.at("/hits/hits/0")).put("doi", "10.987/A");
        replies.put("/records1", page.toString());
        command(0, end, "--scan-sources", 1);
        var first = artifacts("reports").getFirst();
        String initial = Files.readString(first);
        contains(initial, "新增 1", "software engineering 样本 1", "10.987/A",
                "Zenodo", "https://zenodo.example/records/1", "命中 software engineering");
        for (int i = 0; i < 2; i++) command(0, end, "--scan-sources", 1);
        assertEquals(3, artifacts("reports").size());
        assertEquals(initial, Files.readString(first));
        for (Path file : artifacts("reports")) {
            if (!file.equals(first)) contains(Files.readString(file), "本轮零新增", "历史重复 1");
        }
        int added = 0;
        for (Path path : artifacts("runs")) {
            var log = JSON.readTree(path.toFile());
            assertEquals(end, log.path("windowEnd").asText());
            assertEquals(DataCiteFixtures.WINDOW.start().toString(), log.path("windowStart").asText());
            assertEquals("1970-01-01T00:00:01Z", log.path("startedAt").asText());
            assertEquals(log.path("startedAt"), log.path("endedAt"));
            assertTrue(log.path("keywords").size() > 0);
            assertEquals(1, log.at("/sources/Zenodo/pages").intValue());
            assertEquals(1, log.at("/sources/Zenodo/attempts").intValue());
            assertEquals(0, log.at("/sources/Zenodo/retries").intValue());
            assertEquals("已提交", log.path("historyStatus").asText());
            assertEquals("已发布", log.path("reportStatus").asText());
            assertEquals(log.path("runId").asText() + ".json", path.getFileName().toString());
            assertTrue(Files.isRegularFile(directory.resolve("data").resolve(log.path("reportFile").textValue())));
            added += log.at("/counts/added").intValue();
        }
        assertEquals(3, artifacts("runs").size());
        assertEquals(1, added);
    }

    /** 首轮两个身份命中。次轮 A 失去命中、改标题并得到新来源；B 缺席，额外的 C 从未命中。 */
    @Test void distinguishesTrackedUpdatesFromRecommendationsAndAbsence() throws Exception {
        String end = DataCiteFixtures.WINDOW.end().toString();
        var page = ZenodoFixtures.numberedPage(1, 2, 2, null);
        ((ObjectNode) page.at("/hits/hits/0")).put("doi", "10.987/Test.1");
        replies.put("/records1", page.toString());
        command(0, end, "--scan-sources", 1);
        var first = artifacts("reports").getFirst();
        var next = ZenodoFixtures.numberedPage(1, 1, 1, null);
        ((ObjectNode) next.at("/hits/hits/0")).put("doi", "10.987/Test.1");
        ((ObjectNode) next.at("/hits/hits/0/metadata")).put("title", "修订后的题名").remove("description");
        replies.put("/records1", next.toString());
        replies.put("/dois1", dataPage(1, 1, 2, 2).toString());
        contains(command(0, end, "--scan-sources", 2), "新增 0，历史重复 0，证据变化 0，候选总数 2",
                "未命中但实际取得的已跟踪身份：仅确认 0，证据变化 1");
        var second = artifacts("reports").stream().filter(p -> !p.equals(first)).findFirst().orElseThrow();
        contains(Files.readString(second), "本轮仅跟踪", "新增来源证据", "DataCite", "元数据变化", "标题变为 修订后的题名");
        var store = new CandidateHistoryStore(directory.resolve("data/history-v2.json"));
        var entries = store.load().candidates();
        assertEquals(2, entries.size());
        assertEquals(2, entries.getFirst().sources().size());
        assertEquals(Instant.ofEpochSecond(2), entries.getFirst().lastSeen());
        assertEquals(Instant.ofEpochSecond(1), entries.getLast().lastSeen());
        contains(command(0, end, "--scan-sources", 3), "仅确认 1，证据变化 0");
        assertEquals(Instant.ofEpochSecond(3), store.load().candidates().getFirst().lastSeen());
    }

    /** 用同名普通文件阻挡报告目录；要求历史和日志成功，简报失败且进程非零。 */
    @Test void reportsCommittedHistoryWhenBriefCannotBePublished() throws Exception {
        Files.writeString(Files.createDirectory(directory.resolve("data")).resolve("reports"), "障碍");
        replies.put("/records1", ZenodoFixtures.numberedPage(1, 1, 1, null).toString());
        contains(command(1, DataCiteFixtures.WINDOW.end().toString(), "--scan-sources", 1), "历史已提交，简报发布失败");
        assertEquals(1, new CandidateHistoryStore(directory.resolve("data/history-v2.json")).load().candidates().size());
        var log = JSON.readTree(artifacts("runs").getFirst().toFile());
        assertEquals("已提交", log.path("historyStatus").asText());
        assertEquals("发布失败", log.path("reportStatus").asText());
        assertTrue(log.path("reportFile").isNull());
        assertEquals(1, log.at("/counts/added").intValue());
        assertEquals("障碍", Files.readString(directory.resolve("data/reports")));
    }

    /** 分别破坏来源响应与历史；两次均仅记录诊断，不发布成功简报或推测历史总量。 */
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void journalsCollectionAndStorageFailures(boolean collection) throws Exception {
        if (collection) replies.remove("/dois1");
        else Files.writeString(Files.createDirectory(directory.resolve("data")).resolve("history-v2.json"), "{");
        command(1, DataCiteFixtures.WINDOW.end().toString(), "--scan-sources", 1);
        assertTrue(artifacts("reports").isEmpty());
        var log = JSON.readTree(artifacts("runs").getFirst().toFile());
        assertEquals("成功", log.at("/sources/Zenodo/status").asText());
        assertEquals(collection ? "失败" : "成功", log.at("/sources/DataCite/status").asText());
        assertEquals(collection ? 2 : 1, log.at("/sources/DataCite/attempts").intValue());
        assertEquals(collection ? 1 : 0, log.at("/sources/DataCite/retries").intValue());
        assertEquals(collection ? "未提交" : "存储失败", log.path("historyStatus").asText());
        assertTrue(log.path("counts").isNull());
        assertEquals("未发布", log.path("reportStatus").asText());
    }

    /** 仓库提交后清理失败时，命令仍使用已提交明细发布简报及日志，并报告非零。 */
    @Test void journalsConfirmedCommitAfterCleanupFailure() throws Exception {
        var base = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        var timeout = Duration.ofSeconds(3);
        var scan = new SourcesScanCommand(new ZenodoSource(new ZenodoClient(base.resolve("/records"), timeout)),
                new DataCiteSource(new DataCiteClient(base.resolve("/dois"), timeout)), directory.resolve("keywords"));
        var file = new CandidateHistoryStore(directory.resolve("separate/history.json"));
        var store = new HistoryRepository() {
            /** 回读真实文件，避免替身仅在内存里声称已提交。 */
            @Override public CandidateHistory load() throws IOException { return file.load(); }
            /** 保存成功才抛出携带结果的清理异常。 */
            @Override public HistoryComparison save(CandidateGroups.Result batch, Clock clock, ScanRun run, ScanWindow window) throws IOException {
                throw new CommittedCleanupFailure("提交后清理失败", file.save(batch, clock), new IOException("故障"));
            }
        };
        replies.put("/records1", ZenodoFixtures.numberedPage(1, 1, 1, null).toString());
        var bytes = new java.io.ByteArrayOutputStream();
        try (var stream = new java.io.PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            assertEquals(1, scan.run(store, directory.resolve("data"), "--scan-sources-db",
                    Clock.fixed(DataCiteFixtures.WINDOW.end(), ZoneOffset.UTC), stream, stream));
        }
        assertEquals(1, store.load().candidates().size());
        var record = JSON.readTree(artifacts("runs").getFirst().toFile());
        assertEquals("已提交", record.path("historyStatus").asText());
        assertEquals("已发布", record.path("reportStatus").asText());
        assertEquals(1, record.at("/counts/added").intValue());
        assertEquals("提交后清理失败", record.path("error").asText());
    }

    /** 最后一步的运行日志写入失败时，退出码反映失败，控制台仍能定位已发布的两件产物。 */
    @Test void logFailurePreservesPublishedBriefAndHistory() throws Exception {
        Files.writeString(Files.createDirectory(directory.resolve("data")).resolve("runs"), "障碍");
        contains(command(1, DataCiteFixtures.WINDOW.end().toString(), "--scan-sources", 1),
                "运行记录写入失败", "历史已提交，简报已发布");
        assertTrue(Files.isRegularFile(directory.resolve("data/history-v2.json")));
        assertEquals(1, artifacts("reports").size());
    }

    /** 无效的窗口没有可报告的 UTC 边界，记录两端未执行且不产生历史。 */
    @Test void journalsInvalidWindowBeforeRequests() throws Exception {
        command(1, "bad-window", "--scan-sources", 1);
        assertTrue(requests.isEmpty());
        var log = JSON.readTree(artifacts("runs").getFirst().toFile());
        assertTrue(log.path("windowStart").isNull());
        assertEquals("未执行", log.at("/sources/Zenodo/status").asText());
        assertTrue(artifacts("reports").isEmpty());
    }

    /** @param expected 期望退出码
     * @return 默认窗口的子进程输出 */
    private String run(int expected) throws Exception {
        return run(expected, null);
    }

    /** 子进程日志写到工作目录以外，长报告也不会写满管道阻塞退出。
     * @param expected 预期的进程状态
     * @param end 仅窗口复现用例传入覆盖值
     * @return 标准输出与诊断 */
    private String run(int expected, String end) throws Exception {
        return command(expected, end, "--scan-sources-preview", 0);
    }

    /** 在隔离目录派发指定命令，使真实运行时钟和窗口截止点独立可控。 */
    private String command(int expected, String end, String command, int observed) throws Exception {
        var log = Files.createTempFile("radar-preview-test-", ".log");
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var args = new java.util.ArrayList<String>();
        args.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        if (end != null) {
            args.add("-Dresearchradar.preview.windowEnd=" + end);
        }
        args.addAll(List.of("-cp", cp, getClass().getName(), Integer.toString(server.getAddress().getPort()),
                command, Integer.toString(observed)));
        var process = new ProcessBuilder(args)
                .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS));
            String text = Files.readString(log, StandardCharsets.UTF_8);
            assertEquals(expected, process.exitValue(), text);
            return text;
        } finally {
            process.destroyForcibly();
            Files.deleteIfExists(log);
        }
    }

    /** 通过真实入口分派，仅替换端点和时钟；额外的时钟读取会立即导致测试失败。
     * @param args 随机回环端口 */
    public static void main(String[] args) {
        var base = URI.create("http://127.0.0.1:" + args[0]);
        var timeout = Duration.ofSeconds(3);
        var clock = new Clock() {
            /** 防止各来源、各页各自获取不同截止时刻。 */
            private boolean read;
            /** @return 固定 UTC 时区 */
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            /** @param zone 调用方指定的时区
             * @return 该测试时钟只供 UTC 查询使用 */
            @Override public Clock withZone(ZoneId zone) { throw new UnsupportedOperationException(); }
            /** @return 首次调用读取固定边界 */
            @Override public Instant instant() {
                if (read) {
                    throw new AssertionError("重复读取时钟");
                }
                read = true;
                return DataCiteFixtures.WINDOW.end();
            }
        };
        Clock runtime = args[1].equals("--scan-sources-preview") ? clock
                : Clock.fixed(Instant.ofEpochSecond(Integer.parseInt(args[2])), ZoneOffset.UTC);
        System.exit(Main.run(new String[]{args[1]}, new ZenodoClient(base.resolve("/records"), timeout),
                new DataCiteClient(base.resolve("/dois"), timeout), runtime));
    }
}
