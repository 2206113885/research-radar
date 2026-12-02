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
    /** 多页预览每次查询 50 条，原首页命令仍使用 PAGE_SIZE。 */
    static final int SCAN_PAGE_SIZE = 50;
    /** 公开 DOI 列表地址，可在测试中替换为回环端点。 */
    private final URI endpoint;
    /** 复用两个来源的匿名传输和超时处理。 */
    private final MetadataHttpClient http;

    /** 为正式命令选用公开端点和 30 秒完整响应时限。 */
    DataCiteClient() {
        this(URI.create("https://api.datacite.org/dois"), Duration.ofSeconds(30));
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
        return fetchPage(keywords, window, 1, PAGE_SIZE);
    }

    /** 页号以外的参数由同一查询快照和固定端点重建，包括后页链接可能省略的排序。
     * @param keywords 有序词表
     * @param window 创建时间窗口
     * @param number 本地页号
     * @param size 入口指定的固定页容量
     * @return 已核对状态的响应
     * @throws IOException HTTP 或传输失败 */
    HttpResponse<String> fetchPage(List<String> keywords, ScanWindow window, int number, int size) throws IOException {
        if (number < 1 || size < 1) {
            throw new IllegalArgumentException("页号及容量必须为正");
        }
        String query = MetadataHttpClient.encodeParameter(KeywordQuery.createdWithin(keywords, window));
        // 方括号属于参数名 page[size] 和 page[number]，在线上 URI 中也写成百分号编码。
        URI uri = URI.create(endpoint + "?query=" + query + "&resource-type-id=dataset&sort=-created"
                + "&page%5Bsize%5D=" + size + "&page%5Bnumber%5D=" + number);
        return http.get(uri, "application/vnd.api+json");
    }
}
