/* 异步扫描端到端验收：真实回环 HTTP、独立 Web JAR、随机 PostgreSQL schema。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 分别验证写入授权、并发接纳、跨存储证据与故障状态。 */
class WebScanJarIT extends WebJarTestServer {
    /** @param path 相对扫描路径 @param body 测试正文 @param headers 完整请求头对
     * @return 可并发等待的真实 HTTP 请求结果 */
    private CompletableFuture<HttpResponse<String>> post(String path, String body, String... headers) {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(5))
                .headers(headers).POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }

    /** @return 已接受的任务标识；同时验证 Location 可直接用于轮询 */
    private String accepted(HttpResponse<String> response) throws Exception {
        assertEquals(202, response.statusCode(), response.body());
        var json = HistoryDatabase.JSON.readTree(response.body());
        String id = json.required("runId").asText();
        assertEquals("ACCEPTED", json.required("state").asText());
        assertEquals("/api/v1/scans/" + id, json.required("statusPath").asText());
        assertEquals(json.required("statusPath").asText(), response.headers().firstValue("Location").orElseThrow());
        System.out.println("HTTP 202 POST scans " + response.body());
        return id;
    }

    /** @param id 已接纳标识 @param state 期望的终态 @param stage 期望结束步骤 @return 可供逐项比对的状态 */
    private JsonNode terminal(String id, String state, String stage) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < deadline) {
            var task = get("scans/" + id, 200);
            if (!task.required("endedAt").isNull()) {
                assertEquals(state, task.required("state").asText(), task.toString());
                assertEquals(stage, task.required("stage").asText());
                return task;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("未得到任务终态");
    }

    /** 默认开关关闭，写请求即使携带控制头也无法开始采集。 */
    @Test void writeDisabledByDefault() throws Exception {
        start();
        assertEquals(403, post("scans", "", "X-Radar-Scan", "1").get().statusCode());
        assertEquals(403, post("paper-versions/2612.01234/1", "", "X-Radar-Scan", "1").get().statusCode());
        get("scans/absent", 404);
        assertFalse(Files.exists(directory.resolve("data")));
    }

    /** 并发提交先于放行第二个来源。完成后从独立数据库连接和两个本地文件交叉核对同一 ID。 */
    @Test void admitsOneTaskWhileReadsRemainAvailable() throws Exception {
        var arrived = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        String zenodo = ZenodoFixtures.numberedPage(1, 1, 1, null).toString();
        var server = DataCiteFixtures.serve(exchange -> {
            calls.incrementAndGet();
            arrived.countDown();
            try {
                if (!release.await(15, TimeUnit.SECONDS)) throw new java.io.IOException("测试门闩超时");
            } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
            ZenodoClientTest.reply(exchange, 200, DataCiteFixtures.single(DataCiteFixtures.first()));
        });
        server.createContext("/records", exchange -> {
            calls.incrementAndGet();
            ZenodoClientTest.reply(exchange, 200, zenodo);
        });
        try {
            start(server.getAddress().getPort());
            // 未导入时可登记前置失败，不得触碰来源。随后显式导入，测试同一服务立即可用。
            String unready = accepted(post("scans", "", "X-Radar-Scan", "1").get());
            terminal(unready, "FAILED", "PRECONDITION");
            assertEquals(0, calls.get());
            database.importHistory(CandidateHistory.empty());
            assertEquals(403, post("scans", "", "Origin", "null", "X-Radar-Scan", "1").get().statusCode());
            assertEquals(403, post("scans", "", "Origin", "https://other.invalid", "X-Radar-Scan", "1").get().statusCode());
            assertEquals(403, post("scans", "", "Accept", "application/json").get().statusCode());
            assertEquals(400, post("scans?backend=json", "", "X-Radar-Scan", "1").get().statusCode());
            assertEquals(400, post("scans", "{}", "X-Radar-Scan", "1").get().statusCode());
            // 指定版本也必须通过同一个本机写入边界，额外 URL 参数和正文在控制器前被拒绝。
            String full = "paper-versions/2612.01234/1";
            assertEquals(403, post(full, "", "Origin", "https://other.invalid", "X-Radar-Scan", "1").get().statusCode());
            assertEquals(400, post(full+"?url=other", "", "X-Radar-Scan", "1").get().statusCode());
            assertEquals(400, post(full, "{}", "X-Radar-Scan", "1").get().statusCode());
            assertEquals(404, post(full, "", "X-Radar-Scan", "1").get().statusCode());
            var authority = URI.create(base);
            try (var socket = new java.net.Socket("127.0.0.1", authority.getPort())) {
                socket.setSoTimeout(3000);
                socket.getOutputStream().write(("POST /api/v1/scans HTTP/1.1\r\nHost: other.invalid\r\n"
                        + "X-Radar-Scan: 1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                assertTrue(new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8).startsWith("HTTP/1.1 403"));
            }
            var preflight = HttpRequest.newBuilder(URI.create(base + "scans"))
                    .header("Origin", "https://other.invalid").header("Access-Control-Request-Method", "POST")
                    .header("Access-Control-Request-Headers", "X-Radar-Scan")
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
            var denied = client.send(preflight, HttpResponse.BodyHandlers.ofString());
            assertTrue(denied.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
            assertEquals(0, calls.get());
            var requests = new ArrayList<CompletableFuture<HttpResponse<String>>>();
            for (int i = 0; i < 8; i++) requests.add(post("scans", "", "X-Radar-Scan", "1",
                    "Origin", "http://" + authority.getAuthority()));
            String id = null;
            for (var request : requests) {
                var response = request.get(6, TimeUnit.SECONDS);
                if (response.statusCode() == 202) {
                    assertNull(id, "只能接纳一轮");
                    id = accepted(response);
                } else assertEquals(409, response.statusCode(), response.body());
            }
            assertNotNull(id);
            assertTrue(arrived.await(5, TimeUnit.SECONDS));
            var running = get("scans/" + id, 200);
            var listing = get("scans", 200);
            assertEquals(running, listing.required("active"));
            assertEquals(unready, listing.at("/finished/0/runId").asText());
            assertEquals("RUNNING", running.required("state").asText());
            assertEquals("成功", running.at("/sources/Zenodo/status").asText());
            assertEquals("采集中", running.at("/sources/DataCite/status").asText());
            // 数据库状态行在整个网络等待期间应可立即加锁。
            try (var st = connection.createStatement()) {
                st.executeQuery("SELECT * FROM migration_state FOR UPDATE NOWAIT").close();
            }
            get("runs/" + id, 404);
            assertEquals(0, get("candidates", 200).required("total").intValue());
            get("health", 200);
            release.countDown();
            var done = terminal(id, "SUCCEEDED", "COMPLETE");
            assertEquals("已提交", done.required("historyStatus").asText());
            assertEquals("已发布", done.required("logStatus").asText());
            assertEquals("已发布", done.required("reportStatus").asText());
            var ledger = database.runs().get(id);
            assertTrue(ledger.published());
            assertEquals(ledger.event().get("counts"), done.required("counts"));
            assertTrue(done.at("/counts/added").intValue() > 0);
            assertEquals(ledger.event(), get("runs/" + id, 200).required("event"));
            assertEquals(ledger.markdown(), Files.readString(directory.resolve("data/reports/" + id + ".md")));
            var log = HistoryDatabase.JSON.readTree(directory.resolve("data/runs/" + id + ".json").toFile());
            assertEquals(id, log.required("runId").asText());
            assertEquals(2, calls.get());
            // 重启后任务登记簿为空；直接用默认制品仍能读回同一个已提交事件。
            stopProcess();
            start();
            assertTrue(get("scans", 200).required("finished").isEmpty());
            get("scans/" + id, 404);
            assertEquals(ledger.event(), get("runs/" + id, 200).required("event"));
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    /** 真实 Spring 生命周期在来源等候时中断工作线程。关闭后独立读取库，验证没有提交半批。 */
    @Test void closesProcessDuringCollection() throws Exception {
        var arrived = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var dataCiteCalls = new java.util.concurrent.atomic.AtomicInteger();
        var server = DataCiteFixtures.serve(exchange -> {
            dataCiteCalls.incrementAndGet();
            ZenodoClientTest.reply(exchange, 200, DataCiteFixtures.single(DataCiteFixtures.first()));
        });
        server.createContext("/records", exchange -> {
            try (exchange) {
                arrived.countDown();
                try {
                    release.await(15, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
        });
        try {
            database.importHistory(CandidateHistory.empty());
            start(server.getAddress().getPort());
            String id = accepted(post("scans", "", "X-Radar-Scan", "1").get());
            assertTrue(arrived.await(5, TimeUnit.SECONDS));
            assertEquals("COLLECTION", get("scans/" + id, 200).required("stage").asText());
            stopProcess();
            assertEquals(0, dataCiteCalls.get());
            assertEquals(CandidateHistory.empty(), database.read());
            start();
            get("scans/" + id, 404);
            get("runs/" + id, 404);
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    /** 同一进程依次经历来源、事务、简报和日志故障；每轮终态可查询，下一轮重新获得资格。 */
    @Test void distinguishesScanFailuresAndProtectsJson() throws Exception {
        var body = new java.util.concurrent.atomic.AtomicReference<>("invalid");
        var server = DataCiteFixtures.serve(exchange -> ZenodoClientTest.reply(exchange, 200, body.get()));
        String zenodo = ZenodoFixtures.numberedPage(1, 1, 1, null).toString();
        server.createContext("/records", exchange -> ZenodoClientTest.reply(exchange, 200, zenodo));
        var original = Files.readAllBytes(file);
        Path data = Files.createDirectory(directory.resolve("data"));
        Files.copy(file, data.resolve("history-v2.json"));
        database.importHistory(CandidateHistory.empty());
        try (var ddl = connection.createStatement()) {
            start(server.getAddress().getPort());
            var collect = terminal(accepted(post("scans", "", "X-Radar-Scan", "1").get()), "FAILED", "COLLECTION");
            assertEquals("失败", collect.at("/sources/DataCite/status").asText());
            assertEquals(CandidateHistory.empty(), database.read());
            body.set(DataCiteFixtures.single(DataCiteFixtures.first()));
            ddl.execute("CREATE FUNCTION fail_event() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                    + "RAISE EXCEPTION 'private-sql-sentinel'; END $$");
            ddl.execute("CREATE TRIGGER fail_event BEFORE INSERT ON scan_run FOR EACH ROW EXECUTE FUNCTION fail_event()");
            String id = accepted(post("scans", "", "X-Radar-Scan", "1").get());
            var storage = terminal(id, "FAILED", "STORAGE");
            assertEquals("存储失败", storage.required("historyStatus").asText());
            assertTrue(storage.required("counts").isNull());
            assertEquals(CandidateHistory.empty(), database.read());
            assertEquals(0, get("runs", 200).required("total").asInt());
            assertFalse(Files.readString(data.resolve("runs/" + id + ".json")).contains("private-sql-sentinel"));
            assertFalse(Files.readString(directory.resolve("server.log")).contains("private-sql-sentinel"));
            ddl.execute("DROP TRIGGER fail_event ON scan_run");
            // 延迟约束触发器直到 COMMIT 才返回 SQLSTATE 40003（完成状态未知）。
            // 独立连接能看见本例已回滚；任务必须只报告客户当时掌握的证据。
            ddl.execute("CREATE FUNCTION unknown_commit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                    + "RAISE EXCEPTION USING ERRCODE='40003', MESSAGE='fixture'; END $$");
            ddl.execute("CREATE CONSTRAINT TRIGGER unknown_commit AFTER INSERT ON scan_run "
                    + "DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION unknown_commit()");
            id = accepted(post("scans", "", "X-Radar-Scan", "1").get());
            var unknown = terminal(id, "COMMIT_UNKNOWN", "STORAGE");
            assertEquals("提交结果不确定", unknown.required("historyStatus").asText());
            assertTrue(unknown.required("counts").isNull());
            get("runs/" + id, 404);
            ddl.execute("DROP TRIGGER unknown_commit ON scan_run");
            Files.writeString(data.resolve("reports"), "固定阻挡文件");
            id = accepted(post("scans", "", "X-Radar-Scan", "1").get());
            var partial = terminal(id, "PARTIAL", "REPORT");
            assertEquals("已提交", partial.required("historyStatus").asText());
            assertEquals("发布失败", partial.required("reportStatus").asText());
            assertFalse(database.runs().get(id).published());
            Files.delete(data.resolve("reports"));
            var restored = post("runs/" + id + "/recover-report", "", "X-Radar-Scan", "1").get();
            assertEquals(200, restored.statusCode(), restored.body());
            assertTrue(database.runs().get(id).published());
            assertEquals(database.runs().get(id).markdown(), Files.readString(data.resolve("reports/" + id + ".md")));
            Files.move(data.resolve("runs"), data.resolve("saved-logs"));
            Files.writeString(data.resolve("runs"), "固定阻挡文件");
            id = accepted(post("scans", "", "X-Radar-Scan", "1").get());
            var log = terminal(id, "PARTIAL", "LOG");
            assertEquals("已提交", log.required("historyStatus").asText());
            assertEquals("已发布", log.required("reportStatus").asText());
            assertEquals("发布失败", log.required("logStatus").asText());
            assertTrue(database.runs().get(id).published());
            assertArrayEquals(original, Files.readAllBytes(data.resolve("history-v2.json")));
            assertFalse(Files.exists(data.resolve("history-v2.json.lock")));
        } finally { server.stop(0); }
    }

}
