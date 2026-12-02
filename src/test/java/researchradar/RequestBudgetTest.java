/* 传输策略测试：回环服务制造实际 HTTP 状态和半截正文，虚拟等待器使退避可精确断言。 */
package researchradar;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** 分别观察应用层计数、服务端实收次数、等待时长和截止时间。全部请求都发往本机。 */
class RequestBudgetTest {
    /** 固定 HTTP 日期基准，独立于数据查询窗口。 */
    private static final Clock WALL = Clock.fixed(Instant.parse("2026-12-03T00:00:00Z"), ZoneOffset.UTC);
    /** 回环服务记录实际尝试；奇数次按测试故障回应，偶数次成功。 */
    private final AtomicInteger received = new AtomicInteger();
    /** 单调的模拟纳秒计时。 */
    private final AtomicLong nanos = new AtomicLong();
    /** 测试线程记录每次退避。 */
    private final List<Duration> delays = new ArrayList<>();
    /** 捕获计数报告，断言与服务端观察一致。 */
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    /** 用门闩控制未结束的 HTTP 正文。 */
    private final CountDownLatch releaseBody = new CountDownLatch(1);
    /** 已发送状态头与部分正文后通知测试线程。 */
    private final CountDownLatch partialBody = new CountDownLatch(1);
    /** 允许第二次请求在第一条慢连接尚未释放时独立完成。 */
    private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
    /** 默认返回 503，可在用例开始请求之前替换。 */
    private volatile int status = 503;
    /** 可选的服务端最短等待秒数或 HTTP 日期。 */
    private volatile String retryAfter = "";
    /** 令首次响应的正文停在第一个字节处。 */
    private volatile boolean stall;
    /** 每个用例独立分配的服务及其地址。 */
    private HttpServer server;
    private URI uri;

    /** 创建服务但在配置执行器前不启动。 */
    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(workers);
        server.createContext("/dois", this::serve);
        server.start();
        uri = DataCiteFixtures.endpoint(server);
    }

    /** @param exchange 当前尝试；首个响应可故意截住，直到用例结束
     * @throws IOException 本机连接已关闭 */
    private void serve(HttpExchange exchange) throws IOException {
        int number = received.incrementAndGet();
        if (number % 2 == 0) {
            ZenodoClientTest.reply(exchange, 200, "ok");
            return;
        }
        if (!retryAfter.isEmpty()) {
            exchange.getResponseHeaders().set("Retry-After", retryAfter);
        }
        if (!stall) {
            ZenodoClientTest.reply(exchange, status, "fixed");
            return;
        }
        try (exchange) {
            exchange.sendResponseHeaders(status, 2);
            exchange.getResponseBody().write('x');
            exchange.getResponseBody().flush();
            partialBody.countDown();
            try {
                releaseBody.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** 释放尚未收齐的正文和测试线程。 */
    @AfterEach
    void stop() {
        releaseBody.countDown();
        server.stop(0);
        workers.close();
    }

    /** @param limit 整个来源的时限
     * @return 睡眠只推进注入时钟的预算对象 */
    private RequestBudget budget(Duration limit) {
        return new RequestBudget(limit, nanos::get, WALL, delay -> {
            delays.add(delay);
            nanos.addAndGet(delay.toNanos());
        }, new PrintStream(output, true, StandardCharsets.UTF_8));
    }

    /** 四种暂时状态均仅重发一次；429 的合法服务端等待覆盖本地较短的退避。
     * @param code 第一条响应的状态 */
    @ParameterizedTest
    @ValueSource(ints = {429, 502, 503, 504})
    void retriesTransientGet(int code) throws Exception {
        status = code;
        retryAfter = code == 429 ? "3" : "";
        var budget = budget(Duration.ofSeconds(10));
        var http = new MetadataHttpClient("测试端", Duration.ofSeconds(2));
        assertEquals("ok", budget.get(http, uri, "application/json").body());
        assertEquals(List.of(Duration.ofMillis(code == 429 ? 3000 : 500)), delays);
        budget.print();
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("逻辑请求页数 1，应用层尝试 2，重试 1"));
        assertEquals(2, received.get());
    }

    /** 400 即使伴有 Retry-After，仍只尝试一次。 */
    @Test
    void rejectsPermanentResponse() {
        status = 400;
        retryAfter = "1";
        var budget = budget(Duration.ofSeconds(5));
        assertThrows(IOException.class, () -> budget.get(new MetadataHttpClient("测试端", Duration.ofSeconds(2)),
                uri, "application/json"));
        assertTrue(delays.isEmpty());
        assertEquals(1, received.get());
    }

    /** 单次响应时限先于来源时限到期；第二个同页 GET 成功交付完整正文。 */
    @Test
    void retriesIncompleteBody() throws Exception {
        status = 200;
        stall = true;
        var budget = budget(Duration.ofSeconds(5));
        assertEquals("ok", budget.get(new MetadataHttpClient("测试端", Duration.ofMillis(400)),
                uri, "application/json").body());
        assertEquals(0, partialBody.getCount());
        assertEquals(2, received.get());
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("超时"));
    }

    /** 已知为 400 的错误响应正文即使卡住，也不能被降格为可重试的读取超时。 */
    @Test
    void preservesErrorStatusWhenBodyStalls() {
        status = 400;
        stall = true;
        var budget = budget(Duration.ofSeconds(5));
        var failure = assertThrows(IOException.class, () -> budget.get(
                new MetadataHttpClient("测试端", Duration.ofMillis(400)), uri, "application/json"));
        assertEquals(0, partialBody.getCount());
        assertTrue(failure.getMessage().contains("400"));
        assertEquals(1, received.get());
    }

    /** 超过单次等待上限、恰好耗尽来源剩余时间以及巨大整数均须直接停止。
     * @param header 服务端给出的合法秒数 */
    @ParameterizedTest
    @ValueSource(strings = {"5", "11", "999999999999999999999999999999999999999"})
    void stopsRatherThanShorteningRetryAfter(String header) {
        retryAfter = header;
        var budget = budget(Duration.ofSeconds(5));
        var failure = assertThrows(IOException.class, () -> budget.get(
                new MetadataHttpClient("测试端", Duration.ofSeconds(3)), uri, "application/json"));
        assertTrue(failure.getMessage().contains("等待要求超过预算"));
        assertTrue(delays.isEmpty());
        assertEquals(1, received.get());
    }

    /** 跨四页制造四次 503。前三页各重试一次成功，第四页无法再使用额外额度。 */
    @Test
    void sharesThreeRetriesAcrossPages() throws Exception {
        var budget = budget(Duration.ofSeconds(15));
        var http = new MetadataHttpClient("测试端", Duration.ofSeconds(2));
        for (int i = 1; i <= 3; i++) {
            assertEquals(200, budget.get(http, uri.resolve("/dois?page=" + i), "application/json").statusCode());
        }
        var failure = assertThrows(IOException.class, () -> budget.get(http, uri.resolve("/dois?page=4"), "application/json"));
        assertTrue(failure.getMessage().contains("来源重试预算已耗尽"));
        assertEquals(7, received.get());
        assertEquals(List.of(Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(2)), delays);
        budget.print();
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("逻辑请求页数 4，应用层尝试 7，重试 3"));
    }

    /** 模拟调度使退避实际花费超过剩余预算；醒来时不能重发或提前增加重试计数。 */
    @Test
    void rechecksElapsedTimeAfterWaiting() {
        var budget = new RequestBudget(Duration.ofSeconds(2), nanos::get, WALL,
                delay -> nanos.set(Duration.ofSeconds(3).toNanos()), new PrintStream(output));
        var failure = assertThrows(IOException.class, () -> budget.get(
                new MetadataHttpClient("测试端", Duration.ofSeconds(5)), uri, "application/json"));
        assertTrue(failure.getMessage().contains("总耗时预算"));
        assertEquals(1, received.get());
        budget.print();
        assertTrue(output.toString(StandardCharsets.UTF_8).contains("逻辑请求页数 1，应用层尝试 1，重试 0"));
    }

    /** 单次超时为 8 秒，但来源只剩 400 毫秒，真实的门闩正文应受更短上限约束。 */
    @Test
    void capsInFlightWaitToRemainingSourceTime() {
        stall = true;
        status = 200;
        var budget = new RequestBudget(Duration.ofMillis(400), System::nanoTime, WALL, Thread::sleep,
                new PrintStream(output));
        long start = System.nanoTime();
        assertThrows(IOException.class, () -> budget.get(new MetadataHttpClient("测试端", Duration.ofSeconds(8)),
                uri, "application/json"));
        long elapsed = Duration.ofNanos(System.nanoTime() - start).toMillis();
        assertTrue(elapsed >= 300 && elapsed < 2500, "实际毫秒：" + elapsed);
        assertEquals(1, received.get());
        assertEquals(0, partialBody.getCount());
    }

    /** 三种 HTTP 日期表示同一秒。过期日期和无效头回退到本地等待。 */
    @Test
    void parsesHttpDatesAgainstWallClock() {
        for (String value : List.of("Thu, 03 Dec 2026 00:00:03 GMT", "Thursday, 03-Dec-26 00:00:03 GMT",
                "Thu Dec  3 00:00:03 2026")) {
            assertEquals(Duration.ofSeconds(3), RequestBudget.retryDelay(value, WALL.instant()));
        }
        assertEquals(Duration.ZERO, RequestBudget.retryDelay("Sun, 06 Nov 1994 08:49:37 GMT", WALL.instant()));
        assertEquals(Duration.ZERO, RequestBudget.retryDelay("oops", WALL.instant()));
    }

    /** 睡眠收到取消时，调用者看见中断标志且没有第二次 GET。 */
    @Test
    void preservesInterruptDuringBackoff() {
        var budget = new RequestBudget(Duration.ofSeconds(5), nanos::get, WALL,
                delay -> { throw new InterruptedException(); }, new PrintStream(output));
        try {
            assertThrows(IOException.class, () -> budget.get(new MetadataHttpClient("测试端", Duration.ofSeconds(2)),
                    uri, "application/json"));
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, received.get());
        } finally {
            Thread.interrupted();
        }
    }
}
