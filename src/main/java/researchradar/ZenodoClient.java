/*
 * 联网模块：Main 的原文命令和近期扫描共用传输逻辑，每次调用只请求指定的一页。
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
import java.util.List;
import java.util.StringJoiner;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 封装一次公开 Records 查询所需的地址、请求头和等待策略。调用者同步取得状态和正文，
 * 无需处理连接或后台任务，也无需创建本地 Dataset。客户端不持有历史目录的引用。
 */
public final class ZenodoClient {
    /** 原文演示使用固定短语，扫描使用启动时读取的词表。 */
    private static final String RAW_KEYWORD = "software engineering";
    /** 原文命令沿用最初的五条样本，扫描使用 Zenodo Records 允许的匿名页容量。 */
    private static final int RAW_PAGE_SIZE = 5;
    /** 扫描请求与解析器共用的单页上限。 */
    static final int SCAN_PAGE_SIZE = 25;
    /** 让服务端能识别程序版本，并通过公开项目地址找到维护者。 */
    private static final String USER_AGENT =
            "ResearchRadar/0.1.3 (+https://github.com/2206113885/research-radar)";
    /** Records 列表地址，测试可传入本机随机端口。 */
    private final URI endpoint;
    /** 从发出请求到收齐正文的等待上限，两个命令共用。 */
    private final Duration timeout;

    /** 生产入口使用公开 HTTPS 端点，给一次完整查询留出 30 秒等待时间。 */
    public ZenodoClient() {
        this(URI.create("https://zenodo.org/api/records"), Duration.ofSeconds(30));
    }

    /**
     * 保存构造两种查询所需的连接参数，包内测试可以替换服务器和等待时间。
     * @param endpoint 没有查询串或片段的 Records 地址
     * @param timeout 从发送到收到完整正文的等待上限
     */
    ZenodoClient(URI endpoint, Duration timeout) {
        this.endpoint = endpoint;
        this.timeout = timeout;
    }

    /**
     * 发送 GET，等待状态、响应头及 UTF-8 正文全部到齐，并检查 HTTP 状态。
     * @return 成功的原始响应，body() 中保留服务端文本的空白、转义和换行
     * @throws IOException 服务端返回非 2xx、连接失败、等待超时或调用线程被中断时抛出
     */
    public HttpResponse<String> fetch() throws IOException {
        return fetchPage(quotePhrase(RAW_KEYWORD), RAW_PAGE_SIZE, "");
    }

    /**
     * 把每个关键词放入独立的短语，再把整组 OR 条件与同一个创建时间范围相交。
     * @param keywords 配置中至少一个有效关键词的有序快照
     * @param window 本次扫描固定的 UTC 闭区间
     * @return 一次组成、逐页复用的查询表达式，此时仍是普通文本
     */
    static String recentQuery(List<String> keywords, ZenodoScanWindow window) {
        var alternatives = new StringJoiner(" OR ", "(", ")");
        for (String keyword : keywords) {
            alternatives.add(quotePhrase(keyword));
        }
        return alternatives + " AND created:[" + window.start() + " TO " + window.end() + "]";
    }

    /** 在查询语言的双引号内部，反斜杠引入转义，双引号结束短语。先处理原反斜杠，
     * 再处理原引号，括号、冒号、星号和 OR 等文字便留在同一个短语内。
     * @param phrase 一个关键词的原文
     * @return 带外层双引号和必要转义的查询短语 */
    private static String quotePhrase(String phrase) {
        return "\"" + phrase.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    /**
     * 在已配置的端点上重建指定页的请求。服务端提供的链接只通过解析器贡献下一页号。
     * @param query 本次扫描固定的完整查询，由 recentQuery 构造
     * @param page 从 1 开始的本地页号，由扫描循环递增
     * @return 已检查状态的整页原始响应
     * @throws IOException HTTP 状态或传输失败
     */
    HttpResponse<String> fetchRecent(String query, int page) throws IOException {
        return fetchPage(query, SCAN_PAGE_SIZE, "&sort=mostrecent&page=" + page);
    }

    /**
     * 两条命令共用请求头、超时、状态检查和 UTF-8 正文读取，差异只在查询参数。
     * @param query 平台使用的查询表达式，尚未进行 URL 编码
     * @param size 此命令需要的每页条数
     * @param options 本地构造的附加参数，原文命令传空串
     * @return 2xx 响应
     * @throws IOException 连接、等待、响应状态异常或线程被中断
     */
    private HttpResponse<String> fetchPage(String query, int size, String options) throws IOException {
        // 单独编码 q，保留 ?、= 和 & 的结构作用。引号、空格及日期范围只编码一次。
        String encoded = URLEncoder.encode(query, StandardCharsets.UTF_8).replace("+", "%20");
        URI uri = URI.create(endpoint + "?q=" + encoded + "&type=dataset&size=" + size + options);
        HttpRequest request = HttpRequest.newBuilder(uri).GET()
                .header("Accept", "application/json").header("User-Agent", USER_AGENT).timeout(timeout).build();
        // 每次调用在收齐这一页后释放连接。3xx 交给状态检查，重定向也无法改变扫描的目的地。
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            var pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            HttpResponse<String> response;
            try {
                // Java 21 的请求计时不能保证正文及时传完。对完整响应再做有界等待，
                // 即使已收到 200 的响应头、服务端随后停止发送正文，调用者也能取回控制权。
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
