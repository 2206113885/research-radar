/*
 * DataCite 联网模块：为只读命令组装公开 DOIs 列表请求，传输交给 MetadataHttpClient。
 */
package researchradar;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/** 封装 DataCite 的字段名、类型筛选、排序和本地编号分页。 */
final class DataCiteClient {
    /** 正式请求的页容量，解析器据此检查服务端响应。 */
    static final int PAGE_SIZE = 25;
    /** 25 条乘以 20 页，最多接收 500 条原始记录。 */
    static final int MAX_PAGES = 20;
    /** 公开 DOI 列表地址，可在测试中替换为回环端点。 */
    private final URI endpoint;
    /** 复用两个来源的匿名传输和超时处理。 */
    private final MetadataHttpClient http;

    /** 为正式命令选用公开端点和 30 秒完整响应时限。 */
    DataCiteClient() {
        this(URI.create("https://api.datacite.org/dois"), MetadataHttpClient.REQUEST_TIMEOUT);
    }

    /** 绑定单页端点与时限，测试可确定实际发往哪个本机端口。
     * @param endpoint 不含查询串或片段的列表端点
     * @param timeout 收到完整正文的最长等待时间 */
    DataCiteClient(URI endpoint, Duration timeout) {
        this.endpoint = endpoint;
        http = new MetadataHttpClient("DataCite", timeout);
    }

    /** 将精确时间范围放入 query，按 created 降序取得第一页，类型筛选使用平台的独立参数。
     * @param keywords 本轮启用的有序短语
     * @param window 启动时固定的 UTC 闭区间
     * @return 已检查状态的 JSON:API 响应
     * @throws IOException 非 2xx 状态或传输失败 */
    HttpResponse<String> fetchFirstPage(List<String> keywords, ScanWindow window) throws IOException {
        return http.get(pageUri(keywords, window, 1, false), "application/vnd.api+json");
    }

    /** 页号以外的参数由同一查询快照和固定端点重建，包括后页链接可能省略的排序。
     * @param keywords 有序词表
     * @param window 创建时间窗口
     * @param number 本地页号
     * @param budget 当前来源独占的请求预算
     * @return 已核对状态的响应
     * @throws IOException HTTP 或传输失败 */
    HttpResponse<String> fetchPage(List<String> keywords, ScanWindow window, int number, RequestBudget budget)
            throws IOException {
        return budget.get(http, pageUri(keywords, window, number, true), "application/vnd.api+json");
    }

    /** @param keywords 固定词表
     * @param window 固定创建窗口
     * @param number 编号页
     * @param disableFacets 多页模式省略分面汇总，完整 DOI 字段用于校验与分组
     * @return 固定容量、排序及端点构造出的 GET 地址 */
    private URI pageUri(List<String> keywords, ScanWindow window, int number, boolean disableFacets) {
        if (number < 1) {
            throw new IllegalArgumentException("页号必须为正");
        }
        return URI.create(endpoint + "?" + scanParameters(keywords, window, number, disableFacets));
    }

    /** 预览与实际请求使用同一查询参数，不含连接或凭据信息。 */
    static String scanParameters(List<String> keywords, ScanWindow window, int number, boolean disableFacets) {
        String query = MetadataHttpClient.encodeParameter(KeywordQuery.createdWithin(keywords, window));
        // 方括号属于参数名 page[size] 和 page[number]，在线上 URI 中也写成百分号编码。
        return "query=" + query + "&resource-type-id=dataset&sort=-created"
                + (disableFacets ? "&disable-facets=true" : "")
                + "&page%5Bsize%5D=" + PAGE_SIZE + "&page%5Bnumber%5D=" + number;
    }
}
