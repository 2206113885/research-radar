/*
 * 联网模块的离线回归测试：HttpServer 扮演服务端，ZenodoClient 和 Main 使用正式的请求与输出代码。
 */
package researchradar;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** 在测试进程内组合真实套接字与可控响应，独立观察请求、正文、诊断和中断标志。 */
public final class ZenodoClientTest {
    /** 普通本地交互的时间余量，专测超时时才缩短。 */
    private static final Duration NORMAL_TIMEOUT = Duration.ofSeconds(5);

    /** 测试由静态入口启动。 */
    private ZenodoClientTest() {
    }

    /**
     * 逐项运行请求、完整正文及各种失败的断言。
     * @param args 无需命令行参数
     * @throws Exception 本机无法建立服务或测试线程协调失败
     */
    public static void main(String[] args) throws Exception {
        testSuccess();
        testStatusErrors();
        testConnectionFailure();
        testTimeout(false);
        testTimeout(true);
        testInterrupt();
        System.out.println("ZenodoClientTest 通过（GET、参数编码、请求头、完整正文、状态码、连接失败、两种超时与中断恢复）");
    }

    /**
     * 在回环地址启动仅服务本进程的测试端点。端口 0 表示由操作系统分配可用端口。
     * @param handler 本例用于观察请求或制造特定响应的处理器
     * @return 调用者须在 finally 中停止的服务器
     * @throws IOException 本机无法监听时抛出
     */
    static HttpServer serve(HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/records", handler);
        server.start();
        return server;
    }

    /**
     * 用真实分配到的随机端口替换生产端点，保留全部查询条件。
     * @param server 已绑定的服务器
     * @param timeout 本例可等待的时间
     * @return 请求本地服务器的客户端
     */
    static ZenodoClient client(HttpServer server, Duration timeout) {
        return new ZenodoClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()
                + "/api/records"), timeout);
    }

    /**
     * 以 UTF-8 回送已知正文，包括其原有空白。HTTP 的长度单位是字节。
     * @param exchange 当前请求与响应共用的连接上下文
     * @param status 预设状态码
     * @param body 此次测试的服务端文本
     * @throws IOException 响应写入失败时抛出
     */
    static void reply(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    /**
     * 独立写出期望的线上查询串。多行 JSON 包含中文、转义、尾部空格且无末尾换行，
     * 这样可检出重复编码、trim、二次序列化或输出时额外添加换行。
     * @throws IOException 本地监听失败时抛出
     */
    private static void testSuccess() throws IOException {
        String body = "{\r\n  \"title\": \"样本\\n🧪\",\r\n  \"list\": [],\r\n  \"links\":{\"next\":\"?page=2\"}\r\n}  ";
        var calls = new AtomicInteger();
        AtomicReference<List<String>> seen = new AtomicReference<>();
        HttpServer server = serve(exchange -> {
            // 在发送响应之前记录线上原始地址和请求头，断言在主测试线程执行。
            calls.incrementAndGet();
            seen.set(List.of(exchange.getRequestMethod(), exchange.getRequestURI().toASCIIString(),
                    String.valueOf(exchange.getRequestHeaders().getFirst("Accept")),
                    String.valueOf(exchange.getRequestHeaders().getFirst("User-Agent")),
                    Boolean.toString(exchange.getRequestHeaders().containsKey("Authorization"))));
            reply(exchange, 200, body);
        });
        try {
            var output = new ByteArrayOutputStream();
            var errors = new ByteArrayOutputStream();
            try (var out = new PrintStream(output, true, StandardCharsets.UTF_8);
                 var err = new PrintStream(errors, true, StandardCharsets.UTF_8)) {
                int code = Main.runZenodoCommand(client(server, NORMAL_TIMEOUT), out, err);
                check(code == 0 && errors.size() == 0, "成功时的退出码或错误流异常：" + errors);
            }
            check(calls.get() == 1, "即使响应带 next，原文命令也只请求一页");
            check(output.toString(StandardCharsets.UTF_8).equals("HTTP 200" + System.lineSeparator() + body),
                    "状态行或完整正文发生变化");
            check(List.of("GET", "/api/records?q=%22software%20engineering%22&type=dataset&size=5",
                    "application/json", "ResearchRadar/0.4.10.1 (+https://github.com/2206113885/research-radar)",
                    "false").equals(seen.get()), "实际请求不符：" + seen.get());
        } finally {
            server.stop(0);
        }
    }

    /**
     * 检查重定向、参数错误、限流和服务端故障均给出准确状态，并保持成功输出为空。
     * @throws IOException 本地监听失败时抛出
     */
    private static void testStatusErrors() throws IOException {
        for (int status : List.of(302, 400, 429, 500)) {
            HttpServer server = serve(exchange -> reply(exchange, status, "{\"error\":true}"));
            try {
                checkFailure(client(server, NORMAL_TIMEOUT), "HTTP " + status);
            } finally {
                server.stop(0);
            }
        }
    }

    /**
     * 对刚刚停止监听的本地端口发送请求，使连接失败可在离线环境复现。
     * @throws IOException 本地监听失败时抛出
     */
    private static void testConnectionFailure() throws IOException {
        HttpServer server = serve(exchange -> reply(exchange, 200, "{}"));
        ZenodoClient client = client(server, NORMAL_TIMEOUT);
        server.stop(0);
        checkFailure(client, "ConnectException");
    }

    /**
     * 分别模拟响应头迟迟未到，以及收到头以后正文仍未传完。门闩由调用者收尾时释放。
     * @param sendHeaders 是否先写入状态行和声明长度的响应头
     * @throws IOException 本地监听失败时抛出
     */
    private static void testTimeout(boolean sendHeaders) throws IOException {
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean reached = new AtomicBoolean();
        HttpServer server = serve(exchange -> {
            try (exchange) {
                if (sendHeaders) {
                    exchange.sendResponseHeaders(200, 1);
                }
                reached.set(true);
                awaitRelease(release);
            }
        });
        try {
            // nanoTime 适合量经过的时长。请求限时 1 秒，给调度留出余量的 5 秒上限
            // 仍早于服务端自行放行的 8 秒，可以检出“显示超时却一直等到服务端收尾”。
            long start = System.nanoTime();
            checkFailure(client(server, Duration.ofSeconds(1)), "超时");
            Duration elapsed = Duration.ofNanos(System.nanoTime() - start);
            check(elapsed.compareTo(Duration.ofSeconds(5)) < 0, "超时调用耗时超过上限：" + elapsed);
            check(reached.get(), "超时前服务端应已进入预定的等待阶段");
            System.out.println((sendHeaders ? "正文" : "响应头") + "超时实测：" + elapsed.toMillis() + " ms");
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    /**
     * 等服务端确认收到请求后，中断仍在等响应的调用线程，在该线程内读取中断标志。
     * @throws Exception 服务端启动失败或测试主线程自身被中断时抛出
     */
    private static void testInterrupt() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = serve(exchange -> {
            try (exchange) {
                entered.countDown();
                awaitRelease(release);
            }
        });
        var result = new AtomicReference<String>();
        Thread caller = Thread.ofPlatform().unstarted(() -> {
            try {
                client(server, NORMAL_TIMEOUT).fetch();
                result.set("意外成功");
            } catch (IOException failure) {
                result.set(failure.getMessage() + "，中断标志=" + Thread.currentThread().isInterrupted());
            }
        });
        try {
            caller.start();
            check(entered.await(4, TimeUnit.SECONDS), "服务端尚未收到请求");
            caller.interrupt();
            check(caller.join(Duration.ofSeconds(3)), "调用线程未及时返回");
            check("等待 Zenodo 响应时线程被中断，中断标志=true".equals(result.get()), "实际中断结果：" + result.get());
        } finally {
            release.countDown();
            server.stop(0);
            caller.join();
        }
    }

    /**
     * 服务端短暂停在测试指定的阶段，即使客户端有回归也会在上限处结束等待。
     * @param release 由主测试线程释放的门闩
     */
    private static void awaitRelease(CountDownLatch release) {
        try {
            release.await(8, TimeUnit.SECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 用正式命令处理方法捕获两个流，断言调用者得到失败码且诊断出现在错误流。
     * @param client 已配置失败场景的客户端
     * @param expected 诊断中应含有的特征文字
     */
    private static void checkFailure(ZenodoClient client, String expected) {
        var output = new ByteArrayOutputStream();
        var errors = new ByteArrayOutputStream();
        try (var out = new PrintStream(output, true, StandardCharsets.UTF_8);
             var err = new PrintStream(errors, true, StandardCharsets.UTF_8)) {
            int code = Main.runZenodoCommand(client, out, err);
            String diagnostic = errors.toString(StandardCharsets.UTF_8);
            check(code == 1 && output.size() == 0 && diagnostic.contains(expected),
                    "预期失败并报告 " + expected + "，实际返回 " + code + "，诊断：" + diagnostic);
        }
    }

    /**
     * 使用显式断言，使普通 java 命令即可发现回归。
     * @param condition 本例应当成立的条件
     * @param message 失败时用于定位差异的信息
     * @throws AssertionError 条件未满足时抛出
     */
    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
