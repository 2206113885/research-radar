/* 常规 Web 回归：启动真实 Spring MVC 容器，覆盖与 PostgreSQL 独立的输入和错误边界。 */
package researchradar;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import static org.junit.jupiter.api.Assertions.*;

/** 随机端口提供与实际客户端相同的路由、错误处理和 Jackson 3 消息转换。 */
@SpringBootTest(classes = {WebApplication.class, WebApplicationTest.Isolated.class, WebApplicationTest.FaultController.class},
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WebApplicationTest {
    /** 测试使用一份显式无效的配置，环境中即使存在正式库变量也不会连接。 */
    @TestConfiguration(proxyBeanMethods = false)
    static class Isolated {
        /** @return 优先注入测试仓库，将配置错误稳定转换为 503 */
        @Bean @Primary WebRepository unavailable() { return new WebRepository(Map.of()); }
    }

    /** 只在测试上下文注册的路由，可从客户端观察真实 500 消息转换与脱敏。 */
    @RestController
    static class FaultController {
        /** @throws IllegalStateException 模拟含敏感诊断的意外程序错误 */
        @GetMapping("/api/v1/test-fault")
        String fail() { throw new IllegalStateException("secret sentinel"); }
    }

    /** Tomcat 成功绑定后注入实际端口。 */
    @LocalServerPort private int port;
    /** Boot 自动配置的 Jackson 3 映射器。 */
    @Autowired private tools.jackson.databind.json.JsonMapper webJson;

    /** @param path 相对 API 路径 @return 实际 HTTP 响应 */
    private HttpResponse<String> get(String path) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/" + path))
                .timeout(Duration.ofSeconds(5)).build();
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }

    /** 缺少配置时进程仍可服务，健康接口返回可解析的 503，过滤原始配置异常。 */
    @Test void startsAndReportsUnavailable() throws Exception {
        var response = get("health");
        assertEquals(503, response.statusCode());
        var error = webJson.readTree(response.body());
        assertEquals("DATABASE_UNAVAILABLE", error.get("code").asString());
        assertFalse(response.body().contains("RADAR_DB_"));
        assertEquals(2, error.size());
    }

    /** 逐项请求也覆盖空参数、重复键与整数溢出；400 优先于测试库的 503。 */
    @ParameterizedTest @ValueSource(strings = {"candidates?page=-1", "candidates?size=0", "runs?size=101",
            "runs?page=2.5", "runs?size=", "candidates?page=2147483648", "runs?size=1&size=2",
            "candidates?q=a&q=b", "candidates?channel=ZENODO&channel=ZENODO",
            "candidates?sort=id-asc&sort=lastSeen-desc", "candidates?page=0&page=0", "candidates?size=1&size=1",
            "candidates?channel=zenodo", "candidates?channel=", "candidates?sort=", "candidates?sort=id",
            "papers?q=%00", "papers?sort=oops", "papers?size=0", "papers?page=1&page=2", "candidates?q=%00", "candidates?page=x", "candidates/abc", "candidates/-1"})
    void rejectsInvalidInput(String path) throws Exception {
        var response = get(path);
        assertEquals(400, response.statusCode());
        assertEquals("INVALID_PARAMETER", webJson.readTree(response.body()).get("code").asString());
    }

    /** 用补充平面字符经真实 URL 编码检查码点上限；合法 200 字进入仓库，非法值在 MVC 层返回 400。 */
    @Test void limitsDecodedCodePointsBeforeCheckingBlank() throws Exception {
        String encoded = java.net.URLEncoder.encode("🔬", java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(503, get("candidates?q=" + encoded.repeat(200)).statusCode());
        assertEquals(400, get("candidates?q=" + encoded.repeat(201)).statusCode());
        assertEquals(400, get("candidates?q=" + "+".repeat(201)).statusCode());
    }

    /** 原始 v2 样本经旧映射器严格往返，再经 Web DTO 编码；任何字段、类型或原文变化都会失败。 */
    @Test void retainsHistoryContract() throws Exception {
        try (var input = getClass().getResourceAsStream("/researchradar/db/history-v2.json")) {
            var expected = HistoryDatabase.JSON.readTree(input);
            var history = CandidateHistoryStore.decode(expected);
            var before = HistoryDatabase.JSON.writeValueAsBytes(history);
            var source = history.candidates().getFirst().sources().getFirst();
            var snapshot = HistoryDatabase.JSON.convertValue(source.snapshots().getFirst(), WebRepository.OBJECT);
            var json = webJson.writeValueAsString(snapshot);
            assertEquals(expected.at("/candidates/0/sources/0/snapshots/0"), HistoryDatabase.JSON.readTree(json));
            assertArrayEquals(before, HistoryDatabase.JSON.writeValueAsBytes(history));
            assertEquals(expected, HistoryDatabase.JSON.readTree(before));
        }
    }

    /** 内部异常的秘密标记不应进入 500 响应，未知路由仍有一致的 JSON 错误结构。 */
    @Test void sanitizesUnexpectedErrorsAndMissingRoutes() throws Exception {
        var internal = get("test-fault");
        assertEquals(500, internal.statusCode());
        assertEquals("INTERNAL_ERROR", webJson.readTree(internal.body()).get("code").asString());
        assertFalse(internal.body().contains("secret sentinel"));
        var missing = get("unknown");
        assertEquals(404, missing.statusCode());
        assertNotNull(webJson.readTree(missing.body()).get("code"));
    }
}
