/*
 * 联网模块：Main 的原文命令和近期扫描共用传输逻辑，每次调用只请求指定的一页。
 */
package researchradar;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.time.Duration;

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
    /** Records 列表地址，测试可传入本机随机端口。 */
    private final URI endpoint;
    /** 通用传输层负责状态检查及完整正文的有界等待。 */
    private final MetadataHttpClient http;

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
        http = new MetadataHttpClient("Zenodo", timeout);
    }

    /**
     * 发送 GET，等待状态、响应头及 UTF-8 正文全部到齐，并检查 HTTP 状态。
     * @return 成功的原始响应，body() 中保留服务端文本的空白、转义和换行
     * @throws IOException 服务端返回非 2xx、连接失败、等待超时或调用线程被中断时抛出
     */
    public HttpResponse<String> fetch() throws IOException {
        return fetchPage(KeywordQuery.quotePhrase(RAW_KEYWORD), RAW_PAGE_SIZE, "");
    }

    /**
     * 在已配置的端点上重建指定页的请求。服务端提供的链接只通过解析器贡献下一页号。
     * @param query 本次扫描固定的完整查询，由 KeywordQuery 构造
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
        String encoded = MetadataHttpClient.encodeParameter(query);
        URI uri = URI.create(endpoint + "?q=" + encoded + "&type=dataset&size=" + size + options);
        return http.get(uri, "application/json");
    }
}
