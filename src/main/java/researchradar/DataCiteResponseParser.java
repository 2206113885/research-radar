/*
 * DataCite 解析模块：检查 JSON:API 首页的整体结构，再把各个 DOI 资源转换为只读预览记录。
 */
package researchradar;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/** 将平台的 JSON 路径、类型和字段取舍封装在一个解析器中，单条坏记录有独立的数组序号。 */
final class DataCiteResponseParser {
    /** 整个正文必须恰好是一个 JSON 文档，重复键也会使字段的解释产生歧义。 */
    private final ObjectMapper mapper = new ObjectMapper().enable(
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    /** 一页的报告依据。有效列表与跳过清单分别保留原响应顺序。
     * @param total 平台 meta.total 报告的查询候选数
     * @param hasNext 响应是否提供了 links.next 链接
     * @param records 通过校验的预览记录
     * @param skipped 未能映射的原数组序号及原因 */
    record Page(long total, boolean hasNext, List<DataCiteRecord> records, List<String> skipped) {
        /** 复制解析期间的暂存列表，保持报告依据稳定。
         * @param total 平台计数
         * @param hasNext 下一页信号
         * @param records 有效项
         * @param skipped 逐条诊断 */
        Page {
            records = List.copyOf(records);
            skipped = List.copyOf(skipped);
        }
    }

    /** 读取平台总数、下一页信号和当前页，只要整页结构有效，就保留其他可解释的同页记录。
     * @param body 成功响应的 UTF-8 正文
     * @param window 构造请求时使用的 UTC 时间窗
     * @return 本页有效项、跳过清单和平台计数
     * @throws IOException 整页 JSON、资源集合或分页信息无效 */
    Page parse(String body, ScanWindow window) throws IOException {
        MetadataPage page = readPage(body);
        JsonNode data = page.rows();
        List<DataCiteRecord> records = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (int i = 0; i < data.size(); i++) {
            try {
                DataCiteRecord record = toRecord(data.get(i), window);
                // 独立预览沿用 V0.1.4 对后备年份的校验；统一候选可显示未识别原文。
                var date = record.publication();
                if (date != null && date.field().equals("publicationYear") && !date.value().matches("[0-9]{4}")) {
                    throw new IllegalArgumentException("publicationYear 需要四位年份");
                }
                records.add(record);
            } catch (IllegalArgumentException invalid) {
                skipped.add("第 " + (i + 1) + " 条：" + invalid.getMessage());
            }
        }
        return new Page(page.total(), page.hasNext(), records, skipped);
    }

    /** 校验整页的共同前提，供两个 DataCite 入口使用。
     * @param body 首页原文
     * @return 带页级证据的原始数组
     * @throws IOException JSON 或首页结构错误 */
    MetadataPage readPage(String body) throws IOException {
        return readPage(body, 1, DataCiteClient.PAGE_SIZE);
    }

    /** 按调用者实际请求的页号、容量校验。后页的非零总数属于全查询，空尾页交由批次核验。
     * @param body 响应原文
     * @param number 请求编号
     * @param capacity 本次请求的容量
     * @return 带原始后页提示的合法数组
     * @throws IOException 整页结构、页号或计数无效 */
    MetadataPage readPage(String body, int number, int capacity) throws IOException {
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JsonProcessingException invalid) {
            throw new IOException("DataCite 响应 JSON 无效：" + invalid.getOriginalMessage(), invalid);
        }
        if (root == null || !root.isObject() || root.has("errors") || !root.path("data").isArray()) {
            throw new IOException("DataCite 需要含 data 数组的成功响应");
        }
        JsonNode data = root.get("data");
        JsonNode total = root.at("/meta/total");
        if (!total.isIntegralNumber() || !total.canConvertToLong() || total.longValue() < 0) {
            throw new IOException("meta.total 需要非负整数");
        }
        JsonNode page = root.at("/meta/page");
        if (!page.isMissingNode() && !(page.isIntegralNumber() && page.canConvertToInt() && page.intValue() == number)) {
            throw new IOException("meta.page 与请求的第 " + number + " 页不符");
        }
        String next = nextLink(root.path("links"));
        if (data.size() > capacity || total.longValue() < data.size()
                || (data.isEmpty() && ((number == 1 && total.longValue() > 0) || !next.isEmpty()))) {
            throw new IOException("DataCite 页面条数与页容量、meta.total 或 links.next 不符");
        }

        return new MetadataPage(data, total.longValue(), true, next);
    }

    /** 只读取官方列表响应的链接信号，无需解析、请求或保存下一页地址。
     * @param links 顶层链接对象，允许省略
     * @return 链接原文，缺失时为空字符串
     * @throws IOException links 或 next 的形状有误 */
    private static String nextLink(JsonNode links) throws IOException {
        if (links.isMissingNode() || links.isNull()) {
            return "";
        }
        if (!links.isObject()) {
            throw new IOException("links 需要对象");
        }
        JsonNode next = links.path("next");
        if (next.isMissingNode() || next.isNull()) {
            return "";
        }
        if (!next.isTextual() || next.textValue().isBlank()) {
            throw new IOException("links.next 需要非空链接");
        }
        return next.textValue();
    }

    /** 区分 JSON:API 资源类型 dois 和科研资源类型 Dataset，并重新核对候选的创建时间。
     * @param item data 数组中的一个元素
     * @param window 已发给平台的闭区间
     * @return 独立于六字段历史模型的一条预览
     * @throws IllegalArgumentException 资源身份、字段类型、标题或创建时间无效 */
    static DataCiteRecord toRecord(JsonNode item, ScanWindow window) {
        if (!"dois".equals(item.path("type").textValue()) || !item.path("attributes").isObject()) {
            throw new IllegalArgumentException("需要 type=dois 和 attributes 对象");
        }
        JsonNode attributes = item.get("attributes");
        if (!"Dataset".equals(attributes.at("/types/resourceTypeGeneral").textValue())) {
            throw new IllegalArgumentException("attributes.types.resourceTypeGeneral 需要 Dataset");
        }
        String id = CandidateFields.readText(item.path("id"), "id");
        String doi = CandidateFields.readText(attributes.path("doi"), "attributes.doi");
        // 在 /dois 中顶层 id 本身就是 DOI。双份身份同时存在时须相符，保留原始拼写。
        if (!DoiIdentity.isName(id) || (!doi.isEmpty() && !DoiIdentity.same(id, doi))) {
            throw new IllegalArgumentException("id 需要 DOI，且须与已给出的 attributes.doi 一致");
        }
        Instant created;
        try {
            created = OffsetDateTime.parse(CandidateFields.readText(attributes.path("created"), "attributes.created")).toInstant();
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException("attributes.created 需要带时区偏移的 ISO 时间", invalid);
        }
        if (!window.contains(created)) {
            throw new IllegalArgumentException("attributes.created 位于本次 UTC 窗口之外");
        }
        List<String> titles = texts(attributes, "titles", "title");
        if (titles.isEmpty()) {
            throw new IllegalArgumentException("attributes.titles 至少需要一个非空标题");
        }
        List<String> descriptions = texts(attributes, "descriptions", "description");
        String repository = CandidateFields.readText(item.at("/relationships/client/data/id"), "relationships.client.data.id");
        return new DataCiteRecord(doi.isEmpty() ? id : doi, titles, descriptions, publication(attributes),
                created, repository, landingPage(CandidateFields.readText(attributes.path("url"), "attributes.url")));
    }

    /** 按响应顺序读取嵌套数组中的每段非空白文字，分别保留多语言标题和多种描述。
     * @param attributes DOI 的属性对象
     * @param array 数组名
     * @param field 数组元素中的文本字段
     * @return 独立的文本列表，允许没有有效文本 */
    private static List<String> texts(JsonNode attributes, String array, String field) {
        List<String> values = new ArrayList<>();
        for (JsonNode entry : arrayEntries(attributes, array)) {
            String value = CandidateFields.readText(entry.path(field), array + "[]." + field);
            if (!value.isEmpty()) {
                values.add(value);
            }
        }
        return values;
    }

    /** 优先读提交者的首个非空 Issued 日期，再读服务的 published，最后读出版年份。
     * @param attributes DOI 的属性对象
     * @return 原文和来源字段，三处都缺失时为 null */
    private static DataCiteRecord.Publication publication(JsonNode attributes) {
        for (JsonNode date : arrayEntries(attributes, "dates")) {
            if ("Issued".equals(date.path("dateType").textValue())) {
                String value = CandidateFields.readText(date.path("date"), "dates[Issued].date");
                if (!value.isEmpty()) {
                    return new DataCiteRecord.Publication("dates[Issued]", value);
                }
            }
        }
        String published = CandidateFields.readText(attributes.path("published"), "attributes.published");
        if (!published.isEmpty()) {
            return new DataCiteRecord.Publication("published", published);
        }
        JsonNode year = attributes.path("publicationYear");
        String value = year.isIntegralNumber() ? year.asText() : CandidateFields.readText(year, "attributes.publicationYear");
        if (value.isEmpty()) {
            return null;
        }
        return new DataCiteRecord.Publication("publicationYear", value);
    }

    /** 可选数组缺失时迭代零次，存在时应由对象组成，避免把损坏的字段当成空列表。
     * @param attributes DOI 的属性对象
     * @param field 数组名
     * @return 可按响应顺序遍历的对象节点
     * @throws IllegalArgumentException 字段或元素类型错误 */
    private static Iterable<JsonNode> arrayEntries(JsonNode attributes, String field) {
        JsonNode value = attributes.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return List.of();
        }
        if (!value.isArray()) {
            throw new IllegalArgumentException(field + " 需要数组");
        }
        for (JsonNode entry : value) {
            if (!entry.isObject()) {
                throw new IllegalArgumentException(field + " 的元素需要对象");
            }
        }
        return value;
    }

    /** 页面地址只取 attributes.url，缺失时由报告显示。预览不会访问这个地址。
     * @param raw 字段原文或空串
     * @return 带主机名的 HTTP(S) URI，缺失时为 null
     * @throws IllegalArgumentException 地址无法解释为公开网页的 URI */
    private static URI landingPage(String raw) {
        if (raw.isEmpty()) {
            return null;
        }
        URI page;
        try {
            page = URI.create(raw);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("attributes.url 的 URI 格式无效", invalid);
        }
        if (page.getHost() == null || !("https".equalsIgnoreCase(page.getScheme())
                || "http".equalsIgnoreCase(page.getScheme()))) {
            throw new IllegalArgumentException("attributes.url 需要带主机名的 HTTP(S) 页面地址");
        }
        return page;
    }
}
