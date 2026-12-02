/* DataCite 适配器：复用 DOI 请求和平台 DTO，补上统一预览需要的身份与关系。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.List;

/** 实现首页契约，以组合方式调用已有客户端，不向业务层暴露 JSON:API。 */
record DataCiteSource(DataCiteClient client) implements DatasetSource {
    /** @return DOI 元数据的发现渠道 */
    @Override
    public DatasetCandidate.Channel channel() {
        return DatasetCandidate.Channel.DATACITE;
    }

    /** {@inheritDoc} */
    @Override
    public SourcePage fetchFirstPage(List<String> keywords, ScanWindow window) throws IOException {
        String body = client.fetchFirstPage(keywords, window).body();
        return new DataCiteResponseParser().readPage(body).candidates(row -> candidate(row, window));
    }

    /** {@inheritDoc} */
    @Override
    public int pageSize() {
        return DataCiteClient.PAGE_SIZE;
    }

    /** {@inheritDoc} */
    @Override
    public int maxPages() {
        return DataCiteClient.MAX_PAGES;
    }

    /** {@inheritDoc} */
    @Override
    public NumberedPage fetchPage(List<String> keywords, ScanWindow window, int number, RequestBudget budget)
            throws IOException {
        var response = client.fetchPage(keywords, window, number, budget);
        var raw = new DataCiteResponseParser().readPage(response.body(), number, pageSize());
        var next = raw.hasNext() ? PageNumbers.read(raw.nextHint(), "page[number]") : java.util.OptionalInt.empty();
        // JSON:API 的顶层 id 是 DOI，原文保留在候选里；分页覆盖依据同一 DOI 比较规则。
        var members = PageMembers.read(raw.rows(), id -> DoiIdentity.isName(id.textValue())
                ? DoiIdentity.key(id.textValue()) : null);
        return new NumberedPage(raw.candidates(row -> candidate(row, window)), members, next);
    }

    /** @param row data 数组元素
     * @param window 查询窗口
     * @return 保留顶层 id 和 attributes.doi 各自拼写的统一候选 */
    private DatasetCandidate candidate(JsonNode row, ScanWindow window) {
        var record = DataCiteResponseParser.toRecord(row, window);
        var attrs = row.get("attributes");
        var date = record.publication();
        var relations = CandidateFields.relations(attrs.path("relatedIdentifiers"),
                "relatedIdentifierType", "relationType", "relatedIdentifier");
        var version = attrs.path("version");
        String label = version.isIntegralNumber() ? version.asText() : CandidateFields.text(attrs, "version");
        // IsVersionOf 指向另一个资源，含义比“概念 DOI”更广，因此这里只记录方向与目标。
        return new DatasetCandidate(channel(), row.get("id").textValue(), record.doi(), record.titles(),
                record.descriptions(), date == null ? null : PublicationDate.read(date.field(), date.value()),
                record.created(), record.repositoryId(), record.landingPage(), "",
                label, "", relations);
    }
}
