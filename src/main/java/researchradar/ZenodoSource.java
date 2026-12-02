/* Zenodo 适配器：与保存流程共享结构和窗口校验，把首页映射为更丰富的只读候选。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 包装 Records 客户端。候选可含部分日期、空页面或版本证据，读取首页无需进入存储模型。 */
record ZenodoSource(ZenodoClient client) implements DatasetSource {
    /** @return 能直接核实仓储平台的发现渠道 */
    @Override
    public DatasetCandidate.Channel channel() {
        return DatasetCandidate.Channel.ZENODO;
    }

    /** {@inheritDoc} */
    @Override
    public SourcePage fetchFirstPage(List<String> keywords, ScanWindow window) throws IOException {
        String query = KeywordQuery.createdWithin(keywords, window);
        return map(client.fetchRecent(query, 1).body(), window).page();
    }

    /** {@inheritDoc} */
    @Override
    public int pageSize() {
        return ZenodoClient.SCAN_PAGE_SIZE;
    }

    /** {@inheritDoc} */
    @Override
    public int maxPages() {
        return ZenodoClient.MAX_PAGES;
    }

    /** {@inheritDoc} */
    @Override
    public NumberedPage fetchPage(List<String> keywords, ScanWindow window, int number, RequestBudget budget)
            throws IOException {
        String query = KeywordQuery.createdWithin(keywords, window);
        return map(client.fetchRecent(query, number, budget).body(), window);
    }

    /** @param body 完整响应原文
     * @param window 请求中使用的窗口
     * @return 通过结构校验的编号页
     * @throws IOException JSON 或分页字段有误 */
    private NumberedPage map(String body, ScanWindow window) throws IOException {
        var page = new ZenodoDatasetParser().readPage(body);
        var mapped = MetadataPage.map(page.hits(), page.total().value(), page.total().exact(),
                page.nextPage().isPresent(), row -> candidate(row, window));
        return new NumberedPage(mapped, PageMembers.read(page.hits(), ZenodoDatasetParser::recordId), page.nextPage());
    }

    /** 按 Records 字段读取候选，conceptrecid 与版本 index 都不能推导出 DOI。
     * @param row hits.hits 数组元素
     * @param window 查询窗口
     * @return 含平台身份和显示元数据的候选 */
    private DatasetCandidate candidate(JsonNode row, ScanWindow window) {
        String id = ZenodoDatasetParser.recordId(row.path("id"));
        var created = ZenodoDatasetParser.checkedCreated(row, id, window);
        var meta = row.path("metadata");
        String primary = ZenodoDatasetParser.text(row, "/metadata/title");
        var titles = segments(primary, meta, "additional_titles", "title");
        var descriptions = segments(CandidateFields.text(meta, "description"), meta,
                "additional_descriptions", "description");
        String doi = DoiIdentity.optionalName(CandidateFields.text(row, "doi"));
        String metadataDoi = DoiIdentity.optionalName(CandidateFields.text(meta, "doi"));
        if (!doi.isEmpty() && !metadataDoi.isEmpty() && !DoiIdentity.same(doi, metadataDoi)) {
            throw new IllegalArgumentException("doi 与 metadata.doi 冲突");
        }
        var relations = CandidateFields.relations(meta.path("related_identifiers"), "scheme", "relation", "identifier");
        String link = CandidateFields.text(row.path("links"), "self_html");
        var index = meta.at("/relations/version/0/index");
        return new DatasetCandidate(channel(), id, doi.isEmpty() ? metadataDoi : doi, titles, descriptions,
                PublicationDate.read("metadata.publication_date", CandidateFields.text(meta, "publication_date")),
                created, channel().label, link.isEmpty() ? null : ZenodoDatasetParser.pageLink(link),
                DoiIdentity.optionalName(CandidateFields.text(row, "conceptdoi")), CandidateFields.text(meta, "version"),
                index.isIntegralNumber() ? index.asText() : "", relations);
    }

    /** 保留原始分段，匹配时不跨越两个标题或两段描述。
     * @param primary 首要文本，描述允许缺失
     * @param meta 元数据对象
     * @param extra 附加文本数组键
     * @param key 数组内的文本键
     * @return 出现顺序与响应一致的非空白文本 */
    private static List<String> segments(String primary, JsonNode meta, String extra, String key) {
        var result = new ArrayList<String>();
        if (!primary.isEmpty()) {
            result.add(primary);
        }
        JsonNode values = meta.path(extra);
        if (!values.isMissingNode() && !values.isNull() && !values.isArray()) {
            throw new IllegalArgumentException(extra + " 需要数组");
        }
        for (var item : values) {
            if (!item.isObject()) {
                throw new IllegalArgumentException(extra + " 的元素需要对象");
            }
            String value = CandidateFields.text(item, key);
            if (!value.isEmpty()) {
                result.add(value);
            }
        }
        return result;
    }
}
