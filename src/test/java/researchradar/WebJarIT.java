/* 最终制品验收：在独立数据库和工作目录启动 web JAR，像浏览器一样通过 TCP 查询。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 使用生产打包入口、真实 PostgreSQL 和固定元数据，继承逐例创建和清理的随机 schema。 */
class WebJarIT extends PostgresTestSchema {
    /** HTTP 连接复用到该用例结束。 */
    private final HttpClient client = HttpClient.newHttpClient();
    /** 全部外部 HTTP(S) 请求在测试 JVM 子进程中都经过该回环代理，供测试检测连接。 */
    private ServerSocket proxy;
    /** 测试拥有的后台服务。 */
    private Process process;
    /** 内嵌 Tomcat 实际绑定的动态端口。 */
    private String base;

    /** 只传递本用例的数据库环境；监听 0 让操作系统直接分配空闲端口。 */
    private void start() throws Exception {
        proxy = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Dhttps.proxyHost=127.0.0.1", "-Dhttp.proxyHost=127.0.0.1",
                "-Dhttps.proxyPort=" + proxy.getLocalPort(), "-Dhttp.proxyPort=" + proxy.getLocalPort(),
                "-jar", Path.of("target/research-radar-0.3.1-web.jar").toAbsolutePath().toString(), "--server.port=0");
        var log = directory.resolve("server.log");
        builder.directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().putAll(env);
        process = builder.start();
        var bound = Pattern.compile("Tomcat started on port (\\d+)");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (process.isAlive() && System.nanoTime() < deadline) {
            var port = bound.matcher(Files.readString(log));
            if (port.find()) {
                base = "http://127.0.0.1:" + port.group(1) + "/api/v1/";
                return;
            }
            Thread.sleep(50);
        }
        fail("最终 Web JAR 未在期限内监听");
    }

    /** 终止并等待独立 JVM，检查采集客户端的默认 HTTP(S) 代理没有收到任何连接。 */
    @AfterEach void stopService() throws Exception {
        client.close();
        if (process != null) {
            process.destroy();
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            }
        }
        if (proxy != null) {
            try (var listener = proxy) {
                listener.setSoTimeout(100);
                assertThrows(SocketTimeoutException.class, () -> listener.accept().close(), "服务尝试了出站 HTTP");
            }
        }
    }

    /** @param path 相对资源地址 @param status 预期 HTTP 状态 @return 经过状态和媒体类型核对的 JSON */
    private JsonNode get(String path, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(6)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("application/json"));
        // 输出只包含固定合成数据，保留可由 Failsafe XML 逐条复查的 HTTP 证据。
        System.out.println("HTTP " + status + " " + path + " " + response.body());
        return HistoryDatabase.JSON.readTree(response.body());
    }

    /** 在真实事务内生成含变化成员的运行，区分发布与待发布；两种详情都应保留字段原文。 */
    @Test void readsCommittedEvidenceWithoutSideEffects() throws Exception {
        byte[] original = Files.readAllBytes(file);
        var seed = new CandidateHistoryStore(file).load(false);
        database.importHistory(seed);
        var groups = new CandidateGroups();
        var added = new DatasetCandidate(DatasetCandidate.Channel.ZENODO, "002", "", List.of("中文测试"),
                List.of(), null, DataCiteFixtures.WINDOW.end(), "", null, "", "", "", List.of());
        groups.add(List.of(new CandidateGroups.Observation(added, List.of("中文"))));
        var clock = Clock.fixed(DataCiteFixtures.WINDOW.end(), java.time.ZoneOffset.UTC);
        var run = new ScanRun(directory, "--scan-sources-db", clock);
        run.keywords = List.of("中文");
        // 生产提交需要双源已完成的覆盖证据。本合成轮次中 Zenodo 有一条，DataCite 是空页。
        run.sources.replaceAll((label, previous) -> {
            int received = label.equals("Zenodo") ? 1 : 0;
            var coverage = new Pagination.Coverage("完整分页", "无下一页", received,
                    Integer.toString(received), received == 0 ? "无候选" : "1/1");
            return new ScanRun.Source("成功", 1, 1, 0, received, received, coverage, null);
        });
        var store = new PostgresHistoryStore(env);
        store.save(groups.result(), clock, run, DataCiteFixtures.WINDOW);
        var other = new ScanRun(directory, "--scan-sources-db", clock);
        other.sources.putAll(run.sources);
        other.keywords = run.keywords;
        store.save(groups.result(), clock, other, DataCiteFixtures.WINDOW);
        database.runs().recover(other.id, directory.resolve("existing-reports"));
        var before = HistoryDatabase.JSON.valueToTree(database.read());
        var event = database.runs().get(run.id);
        var published = database.runs().get(other.id);
        // 从 PostgreSQL 一侧检查事务属性。只读且可重复读的会话才能通过这个测试门槛。
        try (var ddl = connection.createStatement()) {
            ddl.execute("ALTER TABLE migration_state RENAME TO stored_state");
            ddl.execute("""
                    CREATE VIEW migration_state AS SELECT * FROM stored_state
                    WHERE current_setting('transaction_read_only')='on'
                      AND current_setting('transaction_isolation')='repeatable read'
                    """);
        }
        start();
        assertEquals("READY", get("health", 200).path("database").asText());
        // 此处有已发布与待发布的真实事件；同时检查组合搜索经过同一只读事务门槛。
        assertPage("q=title+a&channel=DATACITE&sort=lastSeen-desc", 1, 0);
        var first = get("candidates?size=1", 200);
        assertEquals(3, first.path("total").intValue());
        var item = first.at("/items/0");
        assertEquals(0, item.get("id").intValue());
        assertEquals("10.2/ÄA", item.get("doi").asText());
        assertEquals("标题 B's / A", item.get("title").asText());
        assertEquals(2, item.get("sourceCount").intValue());
        assertEquals("2020-01-01T00:00:00.000000001Z", item.get("firstSeen").asText());
        assertEquals("2020-01-01T00:00:00.000000008Z", item.get("lastSeen").asText());
        assertEquals(1, get("candidates?page=1&size=1", 200).at("/items/0/id").intValue());
        var past = get("candidates?page=2147483647&size=100", 200);
        assertEquals(3, past.path("total").intValue());
        assertTrue(past.get("items").isEmpty());
        var detail = get("candidates/0", 200);
        assertEquals(before.at("/candidates/0/identity"), detail.get("identity"));
        assertEquals(before.at("/candidates/0/sources/0/snapshots"), detail.at("/sources/0/snapshots"));
        assertEquals(before.at("/candidates/0/sources/0/periods"), detail.at("/sources/0/periods"));
        assertEquals("10.2/untracked", get("candidates/1", 200).at("/conflicts/0/identities/2/name").asText());
        var ids = List.of(run.id, other.id).stream().sorted().toList();
        var runs = get("runs", 200);
        assertEquals(20, runs.get("size").intValue());
        assertEquals(2, runs.get("total").intValue());
        assertEquals(ids.getFirst(), runs.at("/items/0/runId").asText());
        assertEquals(ids.getLast(), get("runs?size=1&page=1", 200).at("/items/0/runId").asText());
        var runDetail = get("runs/" + run.id, 200);
        assertFalse(runDetail.get("published").booleanValue());
        assertTrue(get("runs/" + other.id, 200).get("published").booleanValue());
        assertEquals(event.event(), runDetail.get("event"));
        assertEquals(1, runDetail.at("/event/counts/added").intValue());
        assertEquals(1, runDetail.at("/event/changes").size());
        assertEquals("NOT_FOUND", get("candidates/999", 404).path("code").asText());
        assertEquals("NOT_FOUND", get("runs/absent", 404).path("code").asText());
        assertEquals("INVALID_PARAMETER", get("runs?size=-1", 400).path("code").asText());
        // 还原仅供测试的状态视图，然后由原 CLI 读取器比较完整历史与全部事件。
        try (var ddl = connection.createStatement()) {
            ddl.execute("DROP VIEW migration_state");
            ddl.execute("ALTER TABLE stored_state RENAME TO migration_state");
        }
        assertEquals(before, HistoryDatabase.JSON.valueToTree(database.read()));
        assertEquals(event, database.runs().get(run.id));
        assertEquals(published, database.runs().get(other.id));
        try (var st = connection.createStatement(); var rows = st.executeQuery("SELECT count(*) FROM scan_run")) {
            assertTrue(rows.next());
            assertEquals(2, rows.getInt(1));
        }
        assertArrayEquals(original, Files.readAllBytes(file));
        assertFalse(Files.exists(directory.resolve("data")));
    }

    /** @param query 已编码的查询串 @param total 全部符合条件的身份数
     * @param ids 当前页应依次出现的组号 @return 供继续检查展示证据的 JSON 响应 */
    private JsonNode assertPage(String query, int total, int... ids) throws Exception {
        var page = get("candidates?" + query, 200);
        assertEquals(total, page.required("total").intValue(), query);
        var items = page.required("items");
        assertEquals(ids.length, items.size(), query);
        for (int i = 0; i < ids.length; i++)
            assertEquals(ids[i], items.get(i).required("id").intValue(), query);
        return page;
    }

    /** @param phrase 逐字检索的文本 @return 使用 UTF-8 编码的单个 q 参数 */
    private static String search(String phrase) {
        return "q=" + URLEncoder.encode(phrase, StandardCharsets.UTF_8);
    }

    /** 导入三组固定观察。用模糊标点、状态回退和纳秒并列区分常见的错误查询实现。 */
    @Test void searchesLatestObservationsAndPagesWholeGroups() throws Exception {
        try (var input = getClass().getResourceAsStream("/researchradar/db/candidate-search.json")) {
            database.importHistory(CandidateHistoryStore.decode(HistoryDatabase.JSON.readTree(input)));
        }
        var before = database.read();
        start();
        var defaults = assertPage("", 3, 0, 1, 2);
        assertEquals(defaults, assertPage("q=+++&sort=id-asc", 3, 0, 1, 2));
        var item = defaults.at("/items/0");
        assertEquals("建档标题", item.required("title").asText());
        assertEquals("10.2/Shared", item.required("doi").asText());
        assertEquals("最近标题", item.required("latestTitle").asText());
        assertEquals(HistoryDatabase.JSON.readTree("""
                {"channel":"ZENODO","recordId":"42","sourceIndex":0,"periodIndex":1,"snapshotIndex":1}
                """), item.required("latestTitleEvidence"));
        // 第二个标题、同一期第二份快照、原始 DOI 以及第二段描述均参与，逐段独立匹配。
        for (String hit : List.of("iXeD cA", "同一期另一版", "10.2/sHARED", "乙终", "返回状态 A",
                "50%_O'Brien\\稿", "%", "_", "'", "\\")) assertPage(search(hit), 1, 0);
        for (String miss : List.of("建档标题", "已撤回的状态 B", "甲乙", "甲 乙", "最近标题Mixed",
                "50__O", " O'Brien' OR 'x'='x", " Mixed Case ")) assertPage(search(miss), 0);
        assertPage("channel=DATACITE", 2, 0, 2);
        assertPage("channel=ZENODO", 2, 0, 1);
        assertPage(search("返回状态 A") + "&channel=ZENODO", 0);
        // 只在 DataCite 命中时，标题证据仍来自整个组。
        var matched = assertPage(search("返回状态 A") + "&channel=DATACITE", 1, 0);
        assertEquals(item, matched.at("/items/0"));
        assertPage("sort=firstSeen-desc", 3, 1, 2, 0);
        assertPage("sort=lastSeen-desc", 3, 0, 2, 1);
        String filtered = search("共同") + "&channel=DATACITE&sort=lastSeen-desc&size=1";
        assertPage(filtered, 2, 0);
        assertPage(filtered + "&page=1", 2, 2);
        assertPage(filtered + "&page=2", 2);
        assertEquals(before, database.read());
    }

    /** 用同一后台进程观察测试安排的独立状态变化，核对未导入、空历史及旧模型。 */
    @Test void distinguishesEmptyHistoryFromUnreadySchema() throws Exception {
        start();
        assertEquals("SCHEMA_NOT_READY", get("health", 503).path("code").asText());
        get("runs", 503);
        database.importHistory(CandidateHistory.empty());
        assertEquals("UP", get("health", 200).path("status").asText());
        for (String path : List.of("candidates", "runs")) {
            var page = get(path, 200);
            assertEquals(0, page.get("total").intValue());
            assertEquals(20, page.get("size").intValue());
            assertTrue(page.get("items").isEmpty());
        }
        try (var ddl = connection.createStatement()) {
            ddl.execute("ALTER TABLE migration_state DROP CONSTRAINT migration_state_format_version_check");
            ddl.execute("UPDATE migration_state SET format_version=1");
        }
        assertEquals("SCHEMA_NOT_READY", get("health", 503).path("code").asText());
        get("candidates", 503);
        // Web 应答过程中不会为读者升级模型。
        try (var query = connection.createStatement(); var rows = query.executeQuery("SELECT format_version FROM migration_state")) {
            assertTrue(rows.next());
            assertEquals(1, rows.getInt(1));
        }
    }

    /** 指定随机且不存在的库名，pgJDBC 实际连接失败，响应和服务日志均隐藏该连接参数。 */
    @Test void unavailableDatabaseIsSanitized() throws Exception {
        env.put("RADAR_DB_NAME", schema);
        start();
        for (String path : List.of("health", "candidates", "candidates/0", "runs", "runs/absent")) {
            var error = get(path, 503);
            assertEquals("DATABASE_UNAVAILABLE", error.path("code").asText());
            assertFalse(error.toString().contains(schema));
        }
        assertFalse(Files.readString(directory.resolve("server.log")).contains(schema));
    }
}
