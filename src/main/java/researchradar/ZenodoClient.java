/*
 * 联网模块：为 Main 执行一次 Zenodo 元数据查询。ZenodoClientTest 将同一个请求送到本地服务器。
 */
package researchradar;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 封装一次公开 Records 查询所需的地址、请求头和等待策略。调用者同步取得状态和正文，
 * 无需处理连接或后台任务，也无需创建本地 Dataset。客户端不持有历史目录的引用。
 */
public final class ZenodoClient {
    /** 只对参数值编码，引号属于 Zenodo 的短语搜索语法。 */
    private static final String TOPIC = "\"software engineering\"";
    /** 让服务端能识别程序版本，并通过公开项目地址找到维护者。 */
    private static final String USER_AGENT =
            "ResearchRadar/0.0.5 (+https://github.com/2206113885/research-radar)";
    /** 预先构造的只读 GET 请求，每次调用 fetch 都使用相同的筛选条件。 */
    private final HttpRequest request;

    /** 生产入口使用公开 HTTPS 端点，给一次完整查询留出 30 秒等待时间。 */
    public ZenodoClient() {
        this(URI.create("https://zenodo.org/api/records"), Duration.ofSeconds(30));
    }

    /**
     * 组装与生产相同的请求，包内测试可以替换服务器和等待时间。
     * @param endpoint 没有查询串或片段的 Records 地址
     * @param timeout 从发送到收到完整正文的等待上限
     * @throws IllegalArgumentException 地址不适用于 HTTP 请求或等待时间非正时抛出
     */
    ZenodoClient(URI endpoint, Duration timeout) {
        // 单独编码值，保留 ?、= 和 & 作为 URI 结构。用 %20 表示短语内部的空格。
        String topic = URLEncoder.encode(TOPIC, StandardCharsets.UTF_8).replace("+", "%20");
        URI uri = URI.create(endpoint + "?q=" + topic + "&type=dataset&size=5");
        request = HttpRequest.newBuilder(uri)
                .GET()
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .timeout(timeout)
                .build();
    }

    /**
     * 发送 GET，等待状态、响应头及 UTF-8 正文全部到齐，并检查 HTTP 状态。
     * @return 成功的原始响应，body() 中保留服务端文本的空白、转义和换行
     * @throws IOException 服务端返回非 2xx、连接失败、等待超时或调用线程被中断时抛出
     */
    public HttpResponse<String> fetch() throws IOException {
        // connectTimeout 仅用于建立新连接。此命令只取一页，结束时一并关闭客户端资源。
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
            var pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            HttpResponse<String> response;
            try {
                // Java 21 的请求计时不能保证正文及时传完。对完整响应再做有界等待，
                // 即使已收到 200 的响应头、服务端随后停止发送正文，调用者也能取回控制权。
                Duration timeout = request.timeout().orElseThrow();
                response = pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            } catch (TimeoutException failure) {
                pending.cancel(true);
                throw new IOException("等待 Zenodo 完整响应超时", failure);
            } catch (InterruptedException failure) {
                pending.cancel(true);
                Thread.currentThread().interrupt();
                throw new IOException("等待 Zenodo 响应时线程被中断", failure);
            } catch (ExecutionException failure) {
                // 后台 I/O 的异常由 Future 包装；显示根本类别，连接异常即使没有文字也可定位。
                Throwable cause = failure.getCause();
                if (cause instanceof HttpTimeoutException) {
                    throw new IOException("Zenodo HTTP 请求超时（" + cause + "）", cause);
                }
                throw new IOException("Zenodo 网络请求失败（" + cause + "）", cause);
            }
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw new IOException("Zenodo 返回 HTTP " + status + "，查询失败");
            }
            return response;
        }
    }
}
