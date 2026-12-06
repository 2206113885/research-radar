/*
 * DataCite 传输测试：随机回环端口观察在线路上的 GET，分别模拟拒绝连接、慢响应和线程中断。
 */
package researchradar;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.DataCiteFixtures.*;
import static researchradar.ZenodoClientTest.reply;

/** 用真实的 HTTP 客户端发请求，成功和错误的观测都经过正式传输层。 */
class DataCiteClientTest {
    /** 捕获中文、引号、反斜杠及 URL 保留符号，一次解码就应恢复原始搜索表达式。 */
    @Test
    void sendsOneAnonymousEncodedDatasetQuery() throws IOException {
        var seen = new AtomicReference<URI>();
        var headers = new AtomicReference<List<String>>();
        HttpServer server = serve(exchange -> {
            seen.set(exchange.getRequestURI());
            var request = exchange.getRequestHeaders();
            headers.set(List.of(exchange.getRequestMethod(), request.getFirst("Accept"), request.getFirst("User-Agent"),
                    Boolean.toString(request.containsKey("Authorization"))));
            reply(exchange, 200, "一页 UTF-8 正文\n");
        });
        try {
            var client = new DataCiteClient(endpoint(server), Duration.ofSeconds(5));
            var result = client.fetchFirstPage(List.of("代码 审查", "C++ & 100%", "say \"CI\" \\ OR"), WINDOW);
            assertEquals("一页 UTF-8 正文\n", result.body());
            assertEquals(List.of("GET", "application/vnd.api+json",
                    "ResearchRadar/0.4.10.1 (+https://github.com/2206113885/research-radar)", "false"), headers.get());
            assertEquals("/dois", seen.get().getPath());
            String raw = seen.get().getRawQuery();
            assertTrue(raw.contains("%E4%BB%A3%E7%A0%81%20") && raw.contains("C%2B%2B%20%26%20100%25"));
            Map<String, String> parameters = new LinkedHashMap<>();
            for (String parameter : raw.split("&")) {
                // 先分隔再解码，关键词自身的 & 和 + 不会被测试误当成参数或空格。
                String[] pair = parameter.split("=", 2);
                String previous = parameters.put(URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                        URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
                assertNull(previous, "不应重复同一参数");
            }
            assertEquals(Map.of("resource-type-id", "dataset", "sort", "-created", "page[size]", "25",
                    "page[number]", "1", "query", "(\"代码 审查\" OR \"C++ & 100%\" OR \"say \\\"CI\\\" \\\\ OR\")"
                            + " AND created:[2026-11-25T00:00:00.123Z TO 2026-12-02T00:00:00.123Z]"), parameters);
        } finally {
            server.stop(0);
        }
    }

    /** 服务端重定向、限流或失败时保留状态码，每次只发一次请求。
     * @param status 要模拟的非成功状态 */
    @ParameterizedTest
    @ValueSource(ints = {302, 429, 503})
    void reportsStatusWithoutFollowingOrRetrying(int status) throws IOException {
        var calls = new AtomicInteger();
        HttpServer server = serve(exchange -> {
            calls.incrementAndGet();
            exchange.getResponseHeaders().set("Location", "/dois?second");
            reply(exchange, status, "{}");
        });
        try {
            assertTrue(failure(endpoint(server), Duration.ofSeconds(4)).contains("DataCite 返回 HTTP " + status));
            assertEquals(1, calls.get());
        } finally {
            server.stop(0);
        }
    }

    /** 向已释放的端口发起连接，诊断应能定位到服务名和连接失败。 */
    @Test
    void reportsRefusedConnection() throws IOException {
        var server = serve(exchange -> reply(exchange, 200, "{}"));
        URI uri = endpoint(server);
        server.stop(0);
        String error = failure(uri, Duration.ofSeconds(3));
        assertTrue(error.contains("DataCite") && error.contains("ConnectException"), error);
    }

    /** 在响应头到达前或正文收齐前停住服务，检查诊断与实际返回时间。
     * @param headers 是否先送出 HTTP 200 响应头 */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void boundsHeaderAndBodyWait(boolean headers) throws IOException {
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var server = serve(exchange -> {
            try (exchange) {
                if (headers) {
                    exchange.sendResponseHeaders(200, 1);
                }
                reached.countDown();
                awaitRelease(release);
            }
        });
        try {
            long started = System.nanoTime();
            String error = failure(endpoint(server), Duration.ofSeconds(1));
            Duration elapsed = Duration.ofNanos(System.nanoTime() - started);
            assertEquals(0, reached.getCount(), "须先到达预定的响应阶段");
            assertTrue(error.contains("DataCite") && error.contains("超时"), error);
            assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) < 0, elapsed.toString());
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    /** 在服务器已收到请求时中断调用线程，检查它能及时返回且上层仍能观察到中断标志。 */
    @Test
    void restoresTheInterruptedFlag() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var server = serve(exchange -> {
            try (exchange) {
                entered.countDown();
                awaitRelease(release);
            }
        });
        var client = new DataCiteClient(endpoint(server), Duration.ofSeconds(5));
        var result = new AtomicReference<String>();
        Thread caller = Thread.ofPlatform().unstarted(() -> {
            try {
                client.fetchFirstPage(List.of("代码"), WINDOW);
            } catch (IOException expected) {
                result.set(expected.getMessage() + "/" + Thread.currentThread().isInterrupted());
            }
        });
        try {
            caller.start();
            assertTrue(entered.await(4, TimeUnit.SECONDS));
            caller.interrupt();
            assertTrue(caller.join(Duration.ofSeconds(3)));
            assertEquals("等待 DataCite 响应时线程被中断/true", result.get());
        } finally {
            release.countDown();
            server.stop(0);
            caller.join();
        }
    }

    /** @param uri 测试控制的本机端点
     * @param timeout 客户端的超时时长
     * @return 实际 IOException 的诊断 */
    private static String failure(URI uri, Duration timeout) {
        var client = new DataCiteClient(uri, timeout);
        return assertThrows(IOException.class, () -> client.fetchFirstPage(List.of("代码"), WINDOW)).getMessage();
    }

    /** 服务线程等待测试收尾，八秒的兜底比客户端断言的五秒上限更长。
     * @param release 由主测试线程释放的门闩 */
    private static void awaitRelease(CountDownLatch release) {
        try {
            release.await(8, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
