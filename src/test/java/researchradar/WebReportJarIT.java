/* 前端接口验收：直接启动正式 Web JAR，在独立目录、独立数据库 schema 内比对 HTTP 与持久状态。 */
package researchradar;

import java.net.URI;
import java.net.Socket;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 无需启动采集服务。每次关闭子进程均由基类检查外部 HTTP 代理收到的连接数为零。 */
class WebReportJarIT extends WebJarTestServer {
    /** 原文含非 ASCII 字符、标签、尾空格及不同换行，便于发现转码、裁剪与渲染。 */
    private static final String MARKDOWN = "# 中文简报\r\n\n<div>原文 🔬</div>  \n";

    /** @param path 相对路径 @param post 是否恢复 @param headers 可选请求头 @return 原始 HTTP 响应 */
    private HttpResponse<String> request(String path, boolean post, String... headers) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(5));
        if (post) builder.POST(HttpRequest.BodyPublishers.noBody());
        if (headers.length > 0) builder.headers(headers);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /** @param id 预置事件 @param code 期望 HTTP 状态 @param error 失败时的稳定代码，成功传空 */
    private void recover(String id, int code, String error) throws Exception {
        var response = request("runs/" + id + "/recover-report", true, "X-Radar-Scan", "1",
                "Origin", "http://" + URI.create(base).getAuthority());
        assertEquals(code, response.statusCode(), response.body());
        assertFalse(response.body().contains("private-sentinel"));
        assertFalse(response.body().contains(directory.toString()));
        var json = HistoryDatabase.JSON.readTree(response.body());
        if (error == null) {
            assertTrue(json.required("published").booleanValue());
            assertEquals(id, json.required("runId").asText());
        } else assertEquals(error, json.required("code").asText());
        System.out.println("HTTP " + code + " POST recover-report " + response.body());
    }

    /** @param id 主键 @param published 初始发布确认，原文和事件值固定以便重读比对 */
    private void seed(String id, boolean published) throws Exception {
        try (var sql = connection.prepareStatement("INSERT INTO scan_run VALUES (?,?::jsonb,?,?)")) {
            sql.setString(1, id);
            sql.setString(2, "{\"keywords\":[\"中文\"],\"changes\":[]}");
            sql.setString(3, MARKDOWN);
            sql.setBoolean(4, published);
            sql.executeUpdate();
        }
    }

    /** 同进程连续查询内置、覆盖和损坏词表。固定字段白名单防止路径、驱动配置及异常原文外泄。 */
    @Test void readsEffectiveConfigurationWithWritesDisabled() throws Exception {
        start();
        var bundled = get("config", 200);
        assertEquals(11, bundled.size());
        assertEquals("BUILTIN", bundled.required("keywordSource").asText());
        assertEquals(18, bundled.required("keywordCount").asInt());
        assertEquals(18, bundled.required("keywords").size());
        assertEquals(168, bundled.required("windowHours").asInt());
        assertEquals(30, bundled.required("requestTimeoutSeconds").asInt());
        assertEquals(180, bundled.required("sourceTimeoutSeconds").asInt());
        assertEquals(1, bundled.required("maxRetriesPerPage").intValue());
        assertEquals(3, bundled.required("extraAttemptsPerSource").asInt());
        assertEquals(2, bundled.required("requiredModelVersion").asInt());
        assertFalse(bundled.required("scanEnabled").asBoolean());
        assertEquals(HistoryDatabase.JSON.readTree("""
                [{"channel":"ZENODO","pageSize":25,"maxPages":10},{"channel":"DATACITE","pageSize":25,"maxPages":20}]
                """), bundled.required("sources"));
        var config = Files.createDirectory(directory.resolve("config")).resolve("keywords.txt");
        Files.writeString(config, "# 测试\nRadar\nradar\n中文词\n");
        var local = get("config", 200);
        assertEquals("LOCAL", local.required("keywordSource").asText());
        assertEquals(2, local.required("keywordCount").asInt());
        assertEquals(HistoryDatabase.JSON.readTree("[\"Radar\",\"中文词\"]"), local.required("keywords"));
        Files.write(config, new byte[]{(byte) 0xff});
        var invalid = get("config", 503);
        assertEquals("KEYWORDS_UNAVAILABLE", invalid.required("code").asText());
        assertFalse(invalid.toString().contains(directory.toString()));
        assertFalse(invalid.toString().contains("keywords.txt"));
        assertEquals(2, invalid.size());
        recover("absent", 403, "WRITE_FORBIDDEN");
    }

    /** 确认合法同源读取及无 Origin 的工具读。拒绝外部或 null Origin，错误 Host 的请求也不能读。 */
    @Test void guardsReadsAndWritesBeforeRouting() throws Exception {
        start(0, true);
        String origin = "http://" + URI.create(base).getAuthority();
        assertEquals(200, request("config", false, "Origin", origin).statusCode());
        assertTrue(get("config", 200).required("scanEnabled").asBoolean());
        for (String other : new String[]{"https://other.invalid", "null"}) {
            assertEquals(403, request("config", false, "Origin", other).statusCode());
            assertEquals(403, request("runs/test/report", false, "Origin", other).statusCode());
            assertEquals(403, request("runs/test/recover-report", true, "Origin", other, "X-Radar-Scan", "1").statusCode());
        }
        try (var socket = new Socket("127.0.0.1", URI.create(base).getPort())) {
            socket.setSoTimeout(3000);
            socket.getOutputStream().write(("GET /api/v1/config HTTP/1.1\r\nHost: other.invalid\r\n"
                    + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            assertTrue(new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8).startsWith("HTTP/1.1 403"));
        }
        assertEquals(403, request("runs/test/recover-report", true).statusCode());
        assertEquals(400, request("runs/test/recover-report?dir=temp", true, "X-Radar-Scan", "1").statusCode());
        assertFalse(Files.exists(directory.resolve("data")));
    }

    /** GET 在原文件缺失时直接读取两种发布状态，逐字节比对响应并核对历史、事件和目录。 */
    @Test void readsOriginalReportWithoutPublishing() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load(false));
        var before = database.read();
        seed("unpublished", false);
        seed("published", true);
        start();
        for (String id : new String[]{"unpublished", "published"}) {
            var original = database.runs().get(id);
            var query = HttpRequest.newBuilder(URI.create(base + "runs/" + id + "/report")).build();
            var response = client.send(query, HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, response.statusCode());
            assertEquals("text/plain;charset=UTF-8", response.headers().firstValue("Content-Type").orElseThrow());
            assertEquals("nosniff", response.headers().firstValue("X-Content-Type-Options").orElseThrow());
            assertArrayEquals(MARKDOWN.getBytes(StandardCharsets.UTF_8), response.body());
            assertEquals(original, database.runs().get(id));
        }
        assertTrue(get("runs", 200).at("/items/0/counts").isNull());
        get("runs/absent/report", 404);
        assertEquals(before, database.read());
        assertFalse(Files.exists(directory.resolve("data")));
    }

    /** 在真实 UPDATE 上注入异常，随后重试、删除、放置冲突文件及链接；始终核对原事件及完整历史。 */
    @Test void recoversAndSeparatesFileAndRegistrationFailures() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load(false));
        var before = database.read();
        seed("fixture", false);
        var event = database.runs().get("fixture");
        start(0, true);
        recover("absent", 404, "NOT_FOUND");
        try (var ddl = connection.createStatement()) {
            ddl.execute("CREATE FUNCTION reject_mark() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                    + "RAISE EXCEPTION 'private-sentinel'; END $$");
            ddl.execute("CREATE TRIGGER reject_mark BEFORE UPDATE OF published ON scan_run FOR EACH ROW EXECUTE FUNCTION reject_mark()");
            recover("fixture", 503, "PUBLICATION_UNCONFIRMED");
            assertEquals(event, database.runs().get("fixture"));
            ddl.execute("DROP TRIGGER reject_mark ON scan_run");
        }
        var reports = directory.resolve("data/reports");
        var target = reports.resolve("fixture.md");
        assertEquals(MARKDOWN, Files.readString(target));
        recover("fixture", 200, null);
        var modified = Files.getLastModifiedTime(target);
        recover("fixture", 200, null);
        assertEquals(modified, Files.getLastModifiedTime(target));
        Files.delete(target);
        recover("fixture", 200, null);
        assertEquals(MARKDOWN, Files.readString(target));
        Files.writeString(target, "用户文件");
        recover("fixture", 409, "REPORT_CONFLICT");
        assertEquals("用户文件", Files.readString(target));
        Files.delete(target);
        var other = Files.writeString(directory.resolve("outside.md"), MARKDOWN);
        Files.createSymbolicLink(target, other);
        recover("fixture", 409, "REPORT_CONFLICT");
        assertTrue(Files.isSymbolicLink(target));
        Files.delete(target);
        Files.delete(reports);
        Files.createSymbolicLink(reports, directory);
        recover("fixture", 409, "REPORT_CONFLICT");
        assertFalse(Files.exists(directory.resolve("fixture.md")));
        Files.delete(reports);
        // 文件名长度超过本机文件系统允许值，失败发生在发布阶段，确认标记应继续为假。
        String longId = "a".repeat(256);
        seed(longId, false);
        recover(longId, 500, "REPORT_FILE_FAILED");
        assertFalse(database.runs().get(longId).published());
        assertEquals(MARKDOWN, Files.readString(other));
        assertEquals(new RunLedger.Entry(event.event(), MARKDOWN, true), database.runs().get("fixture"));
        assertEquals(before, database.read());
        assertTrue(get("scans", 200).required("finished").isEmpty());
    }
}
