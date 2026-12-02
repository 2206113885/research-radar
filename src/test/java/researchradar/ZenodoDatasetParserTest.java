/*
 * JSON 映射单元测试：在内存中读取固定响应及字段变体，独立核对领域对象、跳过原因与整页错误。
 */
package researchradar;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import researchradar.model.Dataset;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.ZenodoFixtures.*;

/** 每个测试只改变需要观察的输入，不启动网络或写历史文件。 */
class ZenodoDatasetParserTest {
    /** 每个用例有自己的解析器实例，与命令读取相同的响应格式。 */
    private final ZenodoDatasetParser parser = new ZenodoDatasetParser();

    /** 同页包含两端边界、微秒与时区偏移、HTML、JSON 转义、非数据集和缺失描述。
     * @throws IOException 读取固定样本失败 */
    @Test
    void mapsSixFieldsAndAccountsForEveryHit() throws IOException {
        var result = parser.parse(page(), WINDOW);
        assertEquals(5, result.rawCount());
        assertEquals(List.of("101", "002", "103", "105"), result.datasets().stream().map(Dataset::getId).toList());
        assertEquals(List.of("第 4 条：/metadata/resource_type/type 不是 dataset"), result.skipped());
        assertEquals("", result.datasets().getLast().getDescription());
        Dataset first = result.datasets().getFirst();
        assertEquals("Software Engineering \"回归\" 🧪", first.getTitle());
        assertEquals("<p>中文 &amp; 转义</p>\n路径 C:\\data", first.getDescription());
        assertEquals("Zenodo", first.getSource());
        assertEquals(LocalDate.of(2024, 2, 29), first.getPublicationDate());
        assertEquals(URI.create("https://zenodo.example/records/101"), first.getLink());
        assertThrows(UnsupportedOperationException.class, () -> result.datasets().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.skipped().clear());
    }

    /** 合法的空数组返回零，整页解析失败沿异常路径返回。 */
    @Test
    void acceptsAnEmptyHitsArray() throws IOException {
        var result = parser.parse("{\"hits\":{\"hits\":[]}}", WINDOW);
        assertEquals(0, result.rawCount());
        assertTrue(result.datasets().isEmpty());
        assertTrue(result.skipped().isEmpty());
    }

    /** 数字及带关系的计数都保留精度。缺失总数的满页仍可能需要再请求一次。
     * @throws IOException 构造或解析响应失败 */
    @Test
    void distinguishesExactCountsFromLowerBoundsAndUnknownCounts() throws IOException {
        var root = numberedPage(1, 1, 26, "?page=2");
        var integer = parser.parse(root.toString(), WINDOW);
        assertEquals(new ZenodoDatasetParser.Total(26, true), integer.total());
        assertEquals(2, integer.nextPage().orElseThrow());
        var total = ((ObjectNode) root.path("hits")).putObject("total").put("value", 26);
        total.put("relation", "eq");
        assertEquals(new ZenodoDatasetParser.Total(26, true), parser.parse(root.toString(), WINDOW).total());
        total.put("relation", "gte");
        assertEquals(new ZenodoDatasetParser.Total(26, false), parser.parse(root.toString(), WINDOW).total());
        assertEquals(new ZenodoDatasetParser.Total(0, false), parser.parse(response(), WINDOW).total());
    }

    /** 已提供的分页元数据类型或含义错误时拒绝整页。
     * @param fields 插入外层 JSON 的完整字段组 */
    @ParameterizedTest
    @ValueSource(strings = {"\"hits\":{\"hits\":[],\"total\":-1}", "\"hits\":{\"hits\":[],\"total\":1.5}",
            "\"hits\":{\"hits\":[],\"total\":\"2\"}", "\"hits\":{\"hits\":[],\"total\":{\"value\":2}}",
            "\"hits\":{\"hits\":[{}],\"total\":0}", "\"hits\":{\"hits\":[]},\"links\":[]",
            "\"hits\":{\"hits\":[]},\"links\":{\"next\":true}"})
    void rejectsMalformedPaginationFields(String fields) {
        assertThrows(IOException.class, () -> parser.parse("{" + fields + "}", WINDOW));
    }

    /** 分别检查空正文、错误顶层类型及两层 hits 缺失或类型不符。
     * @param body 独立构造的无效整体结构 */
    @ParameterizedTest
    @ValueSource(strings = {"", "null", "[]", "{}", "{\"hits\":[]}", "{\"hits\":{}}",
            "{\"hits\":{\"hits\":null}}", "{\"hits\":{\"hits\":{}}}"})
    void rejectsMissingOrWrongPageStructure(String body) {
        IOException failure = assertThrows(IOException.class, () -> parser.parse(body, WINDOW));
        assertTrue(failure.getMessage().contains("hits.hits"));
    }

    /** 截断、尾随垃圾、第二个 JSON 文档和重复键都不能产生可保存的部分结果。
     * @param body 语法错误或含糊的响应 */
    @ParameterizedTest
    @ValueSource(strings = {"{\"hits\":{\"hits\":[", "{\"hits\":{\"hits\":[]}}garbage",
            "{\"hits\":{\"hits\":[]}} {}", "{\"hits\":{\"hits\":[],\"hits\":[]}}"})
    void rejectsInvalidJsonDocument(String body) {
        IOException failure = assertThrows(IOException.class, () -> parser.parse(body, WINDOW));
        assertTrue(failure.getMessage().contains("JSON 无效"));
    }

    /** 以独立写出的 26 个元素越过匿名页上限，整页拒绝可避免截断后继续保存。 */
    @Test
    void rejectsOversizedPage() {
        String oversized = String.join(",", Collections.nCopies(26, "{}"));
        String body = "{\"hits\":{\"hits\":[" + oversized + "]}}";
        assertTrue(assertThrows(IOException.class, () -> parser.parse(body, WINDOW))
                .getMessage().contains("页大小"));
    }

    /** 超过 long 上限的整数和前后含空格的字符串 ID 都必须避免有损转换。
     * @throws IOException 固定样本或测试 JSON 读取失败 */
    @Test
    void preservesLargeIntegerAndOpaqueTextIds() throws IOException {
        ObjectNode number = first();
        number.set("id", JSON.readTree("9223372036854775808123"));
        ObjectNode text = first().put("id", " RR-007 ");
        var result = parser.parse(response(number, text), WINDOW);
        assertEquals(List.of("9223372036854775808123", " RR-007 "),
                result.datasets().stream().map(Dataset::getId).toList());
    }

    /** 避免把布尔值、小数、对象或无效整数自动转换成看似可用的身份。
     * @param value 替换原 ID 的 JSON 字面值
     * @throws IOException 固定样本或测试 JSON 读取失败 */
    @ParameterizedTest
    @ValueSource(strings = {"null", "false", "0", "-1", "12.0", "\"  \"", "[]", "{}"})
    void skipsInvalidIdTypes(String value) throws IOException {
        ObjectNode record = first();
        record.set("id", JSON.readTree(value));
        assertSkipped(record, "/id");
    }

    /** 非对象元素也要逐条说明，后续合法元素仍能独立映射。
     * @throws IOException 读取样本失败 */
    @Test
    void identifiesNonObjectHitsByPosition() throws IOException {
        var result = parser.parse(response(JSON.nullNode(), first(), JSON.createArrayNode()), WINDOW);
        assertEquals(3, result.rawCount());
        assertEquals(1, result.datasets().size());
        assertEquals(List.of("第 1 条：记录必须是 JSON 对象", "第 3 条：记录必须是 JSON 对象"), result.skipped());
    }

    /** 对每个必要字段分别制造缺失、null、空白及类型错误，包括仅剩 API self、没有页面地址的情况。
     * @param pointer 字段的 JSON Pointer 路径
     * @throws IOException 读取样本失败 */
    @ParameterizedTest
    @ValueSource(strings = {"/id", "/created", "/metadata/resource_type/type", "/metadata/title",
            "/metadata/publication_date", "/links/self_html"})
    void skipsMissingNullBlankOrWrongFields(String pointer) throws IOException {
        ObjectNode record = first();
        int slash = pointer.lastIndexOf('/');
        ObjectNode parent = (ObjectNode) record.at(pointer.substring(0, slash));
        String field = pointer.substring(slash + 1);
        parent.remove(field);
        assertSkipped(record, pointer);
        parent.putNull(field);
        assertSkipped(record, pointer);
        parent.put(field, "  ");
        assertSkipped(record, pointer);
        parent.put(field, true);
        assertSkipped(record, pointer);
    }

    /** 缺键由固定响应的第 5 条覆盖。这里逐一解析显式 null、空串和纯空白三种 JSON 值。
     * @param value 替换 description 的 JSON 字面量
     * @throws IOException 创建或解析固定响应失败 */
    @ParameterizedTest
    @ValueSource(strings = {"null", "\"\"", "\" \\t\\r\\n　\""})
    void acceptsAbsentDescriptionValues(String value) throws IOException {
        ObjectNode record = first();
        ((ObjectNode) record.path("metadata")).set("description", JSON.readTree(value));
        var page = parser.parse(response(record), WINDOW);
        assertTrue(page.skipped().isEmpty());
        assertEquals(1, page.datasets().size());
        assertEquals("", page.datasets().getFirst().getDescription());
    }

    /** 数字、布尔、数组与对象即使含关键词也属于类型错误，后面的合法记录仍能通过。
     * @param value 非字符串且非 null 的 JSON 值
     * @throws IOException 创建或解析固定响应失败 */
    @ParameterizedTest
    @ValueSource(strings = {"42", "true", "[\"code review\"]", "{\"text\":\"code review\"}"})
    void skipsWrongDescriptionTypes(String value) throws IOException {
        ObjectNode record = first();
        ((ObjectNode) record.path("metadata")).set("description", JSON.readTree(value));
        assertSkipped(record, "/metadata/description 需要字符串或 null");
    }

    /** 前后空白、HTML 与换行均属于有内容的原文，比较整串能检出误用 strip 或清理 HTML。
     * @throws IOException 创建或解析固定响应失败 */
    @Test
    void keepsProvidedDescriptionVerbatim() throws IOException {
        String original = " \t<p>回归 &amp; 🧪</p>\r\n第二行　";
        ObjectNode record = first();
        ((ObjectNode) record.path("metadata")).put("description", original);
        assertEquals(original, parser.parse(response(record), WINDOW).datasets().getFirst().getDescription());
    }

    /** 同条记录既缺描述又缺链接，跳过原因必须指向仍为必填的页面链接。
     * @throws IOException 创建或解析固定响应失败 */
    @Test
    void missingDescriptionStillRequiresAValidLink() throws IOException {
        ObjectNode record = first();
        ((ObjectNode) record.path("metadata")).remove("description");
        ((ObjectNode) record.path("links")).remove("self_html");
        assertSkipped(record, "/links/self_html");
    }

    /** 日期缺少精度、日历上不存在或含时刻时，不能用 created 填补发布日期。
     * @param date 发布日期的替代值
     * @throws IOException 读取样本失败 */
    @ParameterizedTest
    @ValueSource(strings = {"2026", "2026-11", "2026-02-29", "2026-12-02T00:00:00Z"})
    void skipsUnrepresentablePublicationDates(String date) throws IOException {
        ObjectNode record = first();
        ((ObjectNode) record.path("metadata")).put("publication_date", date);
        assertSkipped(record, "/metadata/publication_date");
    }

    /** 无偏移量的时刻、无效日期以及在闭区间外一微秒的记录都要跳过。
     * @param created 顶层创建时间
     * @throws IOException 读取样本失败 */
    @ParameterizedTest
    @ValueSource(strings = {"2026-12-01", "2026-12-01T12:00:00", "2026-11-31T00:00:00Z",
            "2026-11-25T00:00:00.122999Z", "2026-12-02T00:00:00.123001Z"})
    void requiresAnInstantInsideTheRequestedWindow(String created) throws IOException {
        assertSkipped(first().put("created", created), "/created");
    }

    /** 验证缺主机、相对路径、非 HTTP 协议及非法字符均无法作为页面地址。
     * @param value 页面链接字段的替代值
     * @throws IOException 读取样本失败 */
    @ParameterizedTest
    @ValueSource(strings = {"/records/101", "urn:example:101", "https://bad host/101", "https:/records/101"})
    void requiresAnAbsolutePageLink(String value) throws IOException {
        ObjectNode record = first();
        ((ObjectNode) record.path("links")).put("self_html", value);
        assertSkipped(record, "/links/self_html");
    }

    /** 添加一条好的对照记录，核对恰好跳过第一条并指出错误字段。
     * @param invalid 准备检查的记录变体
     * @param field 原因中应列出的字段
     * @throws IOException 读取对照样本失败 */
    private void assertSkipped(ObjectNode invalid, String field) throws IOException {
        var result = parser.parse(response(invalid, first()), WINDOW);
        assertEquals(2, result.rawCount());
        assertEquals(List.of("101"), result.datasets().stream().map(Dataset::getId).toList());
        assertEquals(1, result.skipped().size());
        assertTrue(result.skipped().getFirst().startsWith("第 1 条：" + field), result.skipped().toString());
    }
}
