/*
 * 传输模块：ZenodoClient 和 DataCiteClient 各自构造 URI，由这里发送一次匿名 GET 并收齐正文。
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

/** 封装两个来源相同的连接、状态与等待行为。服务名仅用于让调用者定位错误。 */
final class MetadataHttpClient {
    /** 匿名请求的程序标识及公开项目地址。 */
    private static final String USER_AGENT =
            "ResearchRadar/0.1.5 (+https://github.com/2206113885/research-radar)";
    /** 诊断中显示的元数据服务名。 */
    private final String service;
    /** 从发出请求到完整正文到齐的最长等待时间。 */
    private final Duration timeout;

    /** 创建可在一次或多次页查询中复用的传输配置。
     * @param service 服务名
     * @param timeout 每次 GET 的等待上限 */
    MetadataHttpClient(String service, Duration timeout) {
        this.service = service;
        this.timeout = timeout;
    }

    /** 对单个参数值做一次 UTF-8 编码，空格写作 %20，原文加号写作 %2B。
     * @param value 原始查询表达式
     * @return 可直接放在查询参数等号右侧的值 */
    static String encodeParameter(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    /** 请求指定 URI，只向调用方交付完整的成功响应。
     * @param uri 客户端为本次请求构造的地址
     * @param accept 服务支持的 JSON 媒体类型
     * @return 包含状态码和 UTF-8 原文的 2xx 响应
     * @throws IOException 非成功状态、网络错误、超时或线程中断 */
    HttpResponse<String> get(URI uri, String accept) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(uri).GET()
                .header("Accept", accept).header("User-Agent", USER_AGENT).timeout(timeout).build();
        // 禁止重定向，单页调用始终面向原端点。Java 21 的 close 会释放本次客户端。
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            var pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            HttpResponse<String> response;
            try {
                // sendAsync 的 Future 要等正文收齐才完成。因此服务端即使先发了 200 响应头，
                // 后续卡在正文，也受这里的等待上限约束。
                response = pending.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            } catch (TimeoutException failure) {
                pending.cancel(true);
                throw new IOException("等待 " + service + " 完整响应超时", failure);
            } catch (InterruptedException failure) {
                pending.cancel(true);
                Thread.currentThread().interrupt();
                throw new IOException("等待 " + service + " 响应时线程被中断", failure);
            } catch (ExecutionException failure) {
                Throwable cause = failure.getCause();
                if (cause instanceof HttpTimeoutException) {
                    throw new IOException(service + " HTTP 请求超时（" + cause + "）", cause);
                }
                throw new IOException(service + " 网络请求失败（" + cause + "）", cause);
            }
            int status = response.statusCode();
            if (status < 200 || status >= 300) {
                throw new IOException(service + " 返回 HTTP " + status + "，查询失败");
            }
            return response;
        }
    }
}
