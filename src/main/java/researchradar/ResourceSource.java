/* 科研资源来源。固定平台、检索语法与时间语义集中在这里，CLI 和 Web 共用。 */
package researchradar;

import java.net.URI;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** 两种仓库各自使用官方列表接口、独立词表及凭据。 */
enum ResourceSource {
    GITHUB_REPOSITORY("github", "https://api.github.com/search/repositories", "RADAR_GITHUB_TOKEN", 6, 6500),
    HF_DATASET("huggingface", "https://huggingface.co/api/datasets", "RADAR_HF_TOKEN", 8, 1000);

    /** 词表文件前缀、唯一收件端点、凭据名称和来源请求节奏。 */
    final String slug;
    final URI endpoint;
    final String tokenVariable;
    final int maxTerms;
    final int intervalMillis;

    /** @param slug CLI 后缀和词表名前缀 @param endpoint 唯一生产列表地址
     * @param tokenVariable 本平台专属环境变量 @param maxTerms 词表条目上限
     * @param intervalMillis 前一次请求结束到下一次开始的最小间隔 */
    ResourceSource(String slug, String endpoint, String tokenVariable, int maxTerms, int intervalMillis) {
        this.slug = slug;
        this.endpoint = URI.create(endpoint);
        this.tokenVariable = tokenVariable;
        this.maxTerms = maxTerms;
        this.intervalMillis = intervalMillis;
    }

    /** 一个词对应的查询及其本地窗口字段；参数串只在构造时编码。 */
    record Query(String term, String mode, String parameters) {}

    /** GitHub 分开搜索新建、旧库推送；Hub 检索词和精确标签使用不同参数。 */
    List<Query> queries(List<String> terms, ScanWindow window) {
        if (terms.isEmpty() || terms.size() > maxTerms) throw new IllegalArgumentException("词表超出来源查询预算");
        var result = new ArrayList<Query>();
        for (String term : terms) {
            boolean tag = this == HF_DATASET && term.startsWith("tag:");
            String value = tag ? term.substring(4) : term;
            // Hub 标签可包含命名空间冒号；GitHub 关键词保持纯文本，防止额外限定符。
            String allowed = tag ? "[\\p{L}\\p{N}][\\p{L}\\p{N}._:/-]{0,79}" : "[\\p{L}\\p{N}][\\p{L}\\p{N} ._/-]{0,79}";
            if (!value.matches(allowed))
                throw new IllegalArgumentException("词表需要 1 至 80 字符的普通关键词");
            if (this == GITHUB_REPOSITORY) {
                String start = window.start().truncatedTo(ChronoUnit.SECONDS).toString();
                String range = start + ".." + window.end().truncatedTo(ChronoUnit.SECONDS);
                String base = "\"" + term + "\" is:public fork:false ";
                // API 查询边界按秒放宽；同秒内早于毫秒起点的既有库仍能被 pushed 查询找到。
                result.add(github(term, "created", base + "created:" + range));
                result.add(github(term, "pushed", base + "created:<=" + start + " pushed:" + range));
            } else {
                String fields = "author cardData citation createdAt description disabled downloads gated lastModified private sha tags";
                String params = (tag ? "filter=" : "search=") + MetadataHttpClient.encodeParameter(value)
                        + "&sort=lastModified&direction=-1&gated=false&limit=25&expand=" + fields.replace(" ", "&expand=");
                result.add(new Query(value, tag ? "tag" : "search", params));
            }
        }
        return List.copyOf(result);
    }

    /** 仅构造仓库搜索支持的单个引号短语和限定符。 */
    private static Query github(String term, String mode, String expression) {
        return new Query(term, mode, "q=" + MetadataHttpClient.encodeParameter(expression)
                + "&sort=updated&order=desc&per_page=25&page=1");
    }
}
