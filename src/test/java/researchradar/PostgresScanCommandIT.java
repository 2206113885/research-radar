/* 数据库扫描入口测试：同一回环 HTTP 响应分别交给 JSON 与 JDBC 进程，检查真实落盘结果。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** 使用真正的 Main 分派、JDBC 驱动、两个客户端和报告发布流程；每轮子进程退出后独立读库。 */
class PostgresScanCommandIT extends PostgresTestSchema {
    /** HTTP 线程读取当轮固定响应；每次更改均在前一子进程退出后。 */
    private volatile String zenodo;
    private volatile String dataCite = "{\"meta\":{\"total\":0},\"data\":[]}";
    /** 随机端口仅对本机监听。 */
    private HttpServer server;
    /** 两个后端各有自己的临时工作目录和相同的起始文件。 */
    private Path dbRoot;
    private Path jsonRoot;
    /** 仅带旧档的初始历史，检验扫描期间是否保留六字段证据。 */
    private CandidateHistory seed;

    /** 创建两个相同起点；本方法只写文件，测试自行选择是否显式导入种子。 */
    @BeforeEach void endpoints() throws Exception {
        var sample = new CandidateHistoryStore(file).load();
        seed = new CandidateHistory(2, List.of(), List.of(), sample.legacy());
        dbRoot = directory.resolve("db");
        jsonRoot = directory.resolve("json");
        for (var root : List.of(dbRoot, jsonRoot)) {
            Files.createDirectories(root.resolve("data"));
            HistoryDatabase.JSON.writeValue(root.resolve("data/history-v2.json").toFile(), seed);
            Files.createDirectories(root.resolve("config"));
            Files.writeString(root.resolve("config/keywords.txt"), "software engineering");
        }
        zenodo = page(1, false);
        server = DataCiteFixtures.serve(exchange -> reply(exchange, dataCite));
        server.createContext("/records", exchange -> reply(exchange, zenodo));
    }

    /** 释放本例的回环监听。 */
    @AfterEach void stop() { if (server != null) server.stop(0); }

    /** @param exchange 当前请求 @param body 预制的一页 UTF-8 正文 */
    private static void reply(HttpExchange exchange, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    /** 第一条有 DOI、原始转义链接和纳秒，第二条缺 DOI；修订只改变第一条的标题。 */
    private static String page(int size, boolean revised) throws Exception {
        var page = ZenodoFixtures.numberedPage(1, size, size, null);
        var row = (ObjectNode) page.at("/hits/hits/0");
        row.put("doi", "10.99999/RADAR.A").put("created", "2026-12-01T12:00:00.123456789Z");
        ((ObjectNode) row.get("links")).put("self_html", "https://EXAMPLE.org/R%2fa");
        if (revised) ((ObjectNode) row.get("metadata")).put("title", "修订后的题名");
        return page.toString();
    }

    /** @param root 独立启动目录 @param command 真实参数 @param second 运行时钟的固定秒
     * @param expected 预期退出码 @return 含报告与诊断的完整控制台文本 */
    private String cli(Path root, String command, int second, int expected) throws Exception {
        var log = Files.createTempFile(directory, "cli", ".txt");
        var process = startScan(root, command, second, log);
        try {
            assertTrue(process.waitFor(20, TimeUnit.SECONDS));
            var output = Files.readString(log);
            assertEquals(expected, process.exitValue(), output);
            return output;
        } finally {
            process.destroyForcibly();
        }
    }

    /** 启动真实命令子进程，将等待或强制终止的时机交给各测试。
     * @param root 隔离的工作目录 @param command 正式扫描命令
     * @param second 固定的运行时刻 @param log 合并输出位置 @return 启动的 JVM */
    private Process startScan(Path root, String command, int second, Path log) throws IOException {
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dresearchradar.preview.windowEnd=" + DataCiteFixtures.WINDOW.end(), "-cp", cp,
                SourcesScanTest.class.getName(), Integer.toString(server.getAddress().getPort()), command,
                Integer.toString(second)).directory(root.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().putAll(env);
        return builder.start();
    }

    /** 从本轮控制台定位日志。比较明细、序列化树和两套列表构成独立的入口证据。 */
    private JsonNode log(String output) throws IOException {
        var path = output.lines().filter(line -> line.startsWith("运行记录：")).findFirst().orElseThrow();
        return HistoryDatabase.JSON.readTree(Path.of(path.substring("运行记录：".length())).toFile());
    }

    /** 固定端点、UTC 窗口和观察时钟，仅改变存储命令，逐层检查原文和数组位置。 */
    private JsonNode both(int second) throws Exception {
        var json = log(cli(jsonRoot, "--scan-sources", second, 0));
        var db = log(cli(dbRoot, "--scan-sources-db", second, 0));
        assertEquals("--scan-sources-db", db.path("command").asText());
        assertEquals(json.path("counts"), db.path("counts"));
        assertEquals("已发布", db.path("reportStatus").asText());
        var expected = new CandidateHistoryStore(jsonRoot.resolve("data/history-v2.json")).load();
        assertEquals(HistoryDatabase.JSON.valueToTree(expected), HistoryDatabase.JSON.valueToTree(database.read()));
        return db.path("counts");
    }

    /** 四个时点验证重复、混合、未命中跟踪、跨源及 A→B→A，最后让缺 DOI 来源再声明另一身份。 */
    @Test void comparesBothBackendsAcrossRounds() throws Exception {
        database.importHistory(seed);
        var original = Files.readAllBytes(dbRoot.resolve("data/history-v2.json"));
        assertEquals(1, both(1).path("added").intValue());
        assertEquals(1, both(2).path("duplicates").intValue());
        zenodo = page(2, false);
        var mixed = both(3);
        assertEquals(1, mixed.path("duplicates").intValue());
        assertEquals(1, mixed.path("added").intValue());
        for (var root : List.of(dbRoot, jsonRoot)) Files.writeString(root.resolve("config/keywords.txt"), "不匹配");
        zenodo = page(1, true);
        dataCite = DataCiteFixtures.single(DataCiteFixtures.first());
        assertEquals(1, both(4).path("trackedChanged").intValue());
        var conflict = (ObjectNode) HistoryDatabase.JSON.readTree(page(2, false));
        ((ObjectNode) conflict.at("/hits/hits/1")).put("doi", "10.9/Other");
        zenodo = conflict.toString();
        assertEquals(1, both(5).path("trackedChanged").intValue());
        var history = database.read();
        var entry = history.candidates().getFirst();
        assertEquals(2, entry.sources().size());
        var source = entry.sources().getFirst();
        assertEquals(2, source.snapshots().size());
        assertEquals(List.of(List.of(0), List.of(1), List.of(0)),
                source.periods().stream().map(CandidateHistory.Period::snapshots).toList());
        assertEquals("https://EXAMPLE.org/R%2fa", source.snapshots().getFirst().landingPage().toString());
        assertEquals(123456789, source.snapshots().getFirst().created().getNano());
        assertEquals(2, history.claims().get(1).identities().size());
        assertEquals(seed.legacy(), history.legacy());
        assertArrayEquals(original, Files.readAllBytes(dbRoot.resolve("data/history-v2.json")));
        assertEquals(cli(jsonRoot, "--list-candidates", 0, 0), cli(dbRoot, "--db-list", 0, 0));
    }

    /** 未初始化、尚未导入及 HTTP 失败各自返回非零，原 JSON 字节保留且没有成功报告。 */
    @ParameterizedTest @ValueSource(strings = {"未初始化","未导入","采集失败"})
    void rejectsIncompleteScan(String state) throws Exception {
        if (state.equals("未初始化")) env.put("RADAR_DB_SCHEMA", schema + "_absent");
        if (state.equals("采集失败")) {
            database.importHistory(seed);
            dataCite = "{";
        }
        var original = Files.readAllBytes(dbRoot.resolve("data/history-v2.json"));
        var record = log(cli(dbRoot, "--scan-sources-db", 1, 1));
        assertEquals(state.equals("采集失败") ? "未提交" : "存储失败", record.path("historyStatus").asText());
        assertTrue(record.path("counts").isNull());
        assertFalse(Files.exists(dbRoot.resolve("data/reports")));
        assertEquals(state.equals("采集失败") ? seed : CandidateHistory.empty(), database.read());
        assertArrayEquals(original, Files.readAllBytes(dbRoot.resolve("data/history-v2.json")));
        assertFalse(Files.exists(dbRoot.resolve("data/history-v2.json.lock")));
    }

    /** 从原工作目录运行最终 all JAR。此入口只使用数据库，测试在关闭 HTTP 监听后调用。
     * @param expected 期待的进程退出码
     * @param args 用户直接传给 JAR 的命令与标识
     * @return 合并的中文状态和诊断 */
    private String jar(int expected, String... args) throws Exception {
        var argv = new java.util.ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-jar", Path.of("target/research-radar-0.4.10.2-all.jar").toAbsolutePath().toString()));
        argv.addAll(List.of(args));
        var logFile = Files.createTempFile(directory, "jar", ".log");
        var builder = new ProcessBuilder(argv).directory(dbRoot.toFile()).redirectErrorStream(true)
                .redirectOutput(logFile.toFile());
        builder.environment().putAll(env);
        var process = builder.start();
        try {
            assertTrue(process.waitFor(15, TimeUnit.SECONDS));
            String text = Files.readString(logFile);
            assertEquals(expected, process.exitValue(), text);
            return text;
        } finally {
            process.destroyForcibly();
        }
    }

    /** 从两种不同的中断边界恢复同一份新增简报，并在后续轮次已经推进历史后复核字节。 */
    @ParameterizedTest @ValueSource(booleans = {false,true})
    void recoversOriginalDiscoveryWithoutHttp(boolean afterFile) throws Exception {
        database.importHistory(seed);
        var jsonFile = dbRoot.resolve("data/history-v2.json");
        var jsonBytes = Files.readAllBytes(jsonFile);
        var reports = dbRoot.resolve("data/reports");
        try (var ddl = connection.createStatement()) {
            if (afterFile) {
                // 精确阻断文件写完后的 UPDATE，模拟两种存储之间的停止点。
                ddl.execute("CREATE FUNCTION reject_mark() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                        + "RAISE EXCEPTION '确认状态更新故障'; END $$");
                ddl.execute("CREATE TRIGGER reject_mark BEFORE UPDATE ON scan_run FOR EACH ROW EXECUTE FUNCTION reject_mark()");
            } else {
                Files.writeString(reports, "阻止首次发布");
            }
            var first = log(cli(dbRoot, "--scan-sources-db", 1, 1));
            var id = first.path("runId").asText();
            var entry = database.runs().get(id);
            var path = reports.resolve(id + ".md");
            var bytes = entry.markdown().getBytes(StandardCharsets.UTF_8);
            assertFalse(entry.published());
            assertEquals(1, database.read().candidates().size());
            assertEquals(first.path("counts"), entry.event().get("counts"));
            assertEquals(1, entry.event().at("/counts/added").intValue());
            assertEquals(first.get("keywords"), entry.event().get("keywords"));
            assertEquals(first.get("sources"), entry.event().get("sources"));
            assertEquals(first.get("windowStart"), entry.event().get("windowStart"));
            assertEquals(first.get("windowEnd"), entry.event().get("windowEnd"));
            assertEquals(first.get("startedAt"), entry.event().get("startedAt"));
            assertTrue(entry.event().at("/changes/0/added").booleanValue());
            assertTrue(entry.markdown().contains(id) && entry.markdown().contains("新增 1，历史重复 0"));
            if (afterFile) {
                assertArrayEquals(bytes, Files.readAllBytes(path));
                assertTrue(first.path("reportStatus").asText().contains("文件已核验"));
                ddl.execute("DROP TRIGGER reject_mark ON scan_run");
            } else {
                assertFalse(Files.exists(path));
                Files.delete(reports);
            }

            // 后一轮已确认同一身份。若恢复错误地重新比较，原始“新增 1”就会丢失。
            var second = log(cli(dbRoot, "--scan-sources-db", 2, 0));
            assertEquals(1, second.at("/counts/duplicates").intValue());
            assertTrue(database.runs().get(second.path("runId").asText()).event().path("changes").isEmpty());
            server.stop(0);
            server = null;
            var history = HistoryDatabase.JSON.valueToTree(database.read());
            assertTrue(jar(0, "--db-list-runs").contains(id + " | 待确认发布"));
            assertTrue(jar(0, "--db-run", id).contains("待确认发布"));
            assertTrue(jar(1, "--db-run", "missing").contains("无法确认"));
            jar(0, "--db-recover-report", id);
            assertArrayEquals(bytes, Files.readAllBytes(path));
            var modified = Files.getLastModifiedTime(path);
            jar(0, "--db-recover-report", id);
            assertEquals(modified, Files.getLastModifiedTime(path));
            assertTrue(database.runs().get(id).published());
            assertTrue(jar(0, "--db-list-runs").contains(id + " | 已确认发布"));

            // 即使数据库已记为发布，恢复也不能覆盖用户后来修改的同名文件。
            Files.writeString(path, "保留已有文件");
            assertTrue(jar(1, "--db-recover-report", id).contains("简报文件冲突"));
            assertEquals("保留已有文件", Files.readString(path));
            assertEquals(entry.event(), database.runs().get(id).event());
            assertEquals(history, HistoryDatabase.JSON.valueToTree(database.read()));
            assertArrayEquals(jsonBytes, Files.readAllBytes(jsonFile));
            assertFalse(Files.exists(dbRoot.resolve("data/history-v2.json.lock")));
            try (var count = ddl.executeQuery("SELECT count(*) FROM scan_run")) {
                count.next();
                assertEquals(2, count.getInt(1));
            }
            var hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
            System.out.printf("恢复核验 文件先落盘=%s Run ID=%s 新增=1 重复=0 后轮重复=1 Markdown=%d 字节 SHA-256=%s%n",
                    afterFile, id, bytes.length, java.util.HexFormat.of().formatHex(hash));
        }
    }

    /** 在真实扫描 JVM 写完文件、尚未保存日志时终止它。依靠库内事件重获标识和原始明细。 */
    @Test void recoversAfterProcessTermination() throws Exception {
        database.importHistory(seed);
        try (var ddl = connection.createStatement()) {
            // 咨询锁仅作为测试闸门。释放后主动抛错，即使服务端还在处理断开的客户端也无法登记。
            ddl.execute("SELECT pg_advisory_lock(22022,hashtext(current_schema()))");
            ddl.execute("CREATE FUNCTION hold_mark() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                    + "PERFORM pg_advisory_xact_lock(22022,hashtext(current_schema())); "
                    + "RAISE EXCEPTION '模拟终止时未登记'; END $$");
            ddl.execute("CREATE TRIGGER hold_mark BEFORE UPDATE ON scan_run FOR EACH ROW EXECUTE FUNCTION hold_mark()");
            String id = null;
            var process = startScan(dbRoot, "--scan-sources-db", 1, directory.resolve("terminated.log"));
            try {
                // 从另一连接可见运行并且简报文件已出现，说明历史 COMMIT 和文件发布都已完成。
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
                while (System.nanoTime() < end && process.isAlive()) {
                    try (var rows = ddl.executeQuery("SELECT run_id FROM scan_run")) {
                        if (rows.next() && Files.isRegularFile(dbRoot.resolve("data/reports/" + rows.getString(1) + ".md"))) {
                            id = rows.getString(1);
                            break;
                        }
                    }
                    Thread.sleep(20);
                }
                assertNotNull(id, "未到达提交后的文件发布阶段");
            } finally {
                process.destroyForcibly();
                assertTrue(process.waitFor(5, TimeUnit.SECONDS));
                ddl.execute("SELECT pg_advisory_unlock(22022,hashtext(current_schema()))");
            }
            ddl.execute("DROP TRIGGER hold_mark ON scan_run");
            assertFalse(Files.exists(dbRoot.resolve("data/runs")));
            server.stop(0);
            server = null;
            var entry = database.runs().get(id);
            var history = HistoryDatabase.JSON.valueToTree(database.read());
            assertFalse(entry.published());
            assertEquals(1, entry.event().at("/counts/added").intValue());
            assertTrue(jar(0, "--db-list-runs").contains(id));
            jar(0, "--db-recover-report", id);
            assertTrue(database.runs().get(id).published());
            assertArrayEquals(entry.markdown().getBytes(StandardCharsets.UTF_8),
                    Files.readAllBytes(dbRoot.resolve("data/reports/" + id + ".md")));
            assertEquals(history, HistoryDatabase.JSON.valueToTree(database.read()));
        }
    }

    /** 同名普通文件阻止简报或最后的运行记录发布，已提交的数据库及前一步产物都可读取。 */
    @ParameterizedTest @ValueSource(strings = {"reports","runs"})
    void reportsPartialSuccess(String blocked) throws Exception {
        database.importHistory(CandidateHistory.empty());
        Files.writeString(dbRoot.resolve("data").resolve(blocked), "占位");
        String output = cli(dbRoot, "--scan-sources-db", 1, 1);
        assertEquals(1, database.read().candidates().size());
        if (blocked.equals("reports")) {
            var record = log(output);
            assertEquals("已提交", record.path("historyStatus").asText());
            assertEquals("发布失败", record.path("reportStatus").asText());
            assertEquals(1, record.at("/counts/added").intValue());
        } else {
            assertTrue(output.contains("历史已提交，简报已发布"));
            try (var files = Files.list(dbRoot.resolve("data/reports"))) { assertEquals(1, files.count()); }
        }
    }
}
