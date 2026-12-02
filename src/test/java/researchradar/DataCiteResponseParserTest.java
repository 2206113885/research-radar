/*
 * 映射测试：在同一份合成首页上变换一个输入，检查 DataCite 的字段路径、精度和错误边界。
 */
package researchradar;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.DataCiteFixtures.*;

/** 在内存中读取完整 JSON 文档，区分可跳过的单条输入和必须使整页失败的输入。 */
class DataCiteResponseParserTest {
    /** 每个用例使用自己的正式解析器。 */
    private final DataCiteResponseParser parser = new DataCiteResponseParser();

    /** 两条边界、不同标识拼写、附加标题、第二段描述及一个 Software 都出现在同一页中。 */
    @Test
    void mapsDoiRepositoryArraysAndBothWindowEndpoints() throws IOException {
        var parsed = parser.parse(page(), WINDOW);
        assertEquals(4, parsed.total());
        assertFalse(parsed.hasNext());
        assertEquals(List.of("第 3 条：attributes.types.resourceTypeGeneral 需要 Dataset"), parsed.skipped());
        var rows = parsed.records();
        assertEquals(List.of("10.99999/RADAR.A", "10.99999/radar.b", "10.99999/radar.d"),
                rows.stream().map(DataCiteRecord::doi).toList());
        var first = rows.getFirst();
        assertEquals(List.of("合成样本 A", "CODE REVIEW 样本"), first.titles());
        assertEquals(List.of("第一段", "  持续集成实验  "), first.descriptions());
        assertEquals("cern.zenodo", first.repositoryId());
        assertEquals(URI.create("https://repository.example/datasets/a"), first.landingPage());
        assertEquals(WINDOW.end(), first.created());
        assertEquals(WINDOW.start(), rows.getLast().created());
        assertEquals(new DataCiteRecord.Publication("dates[Issued]", "2020-03"), first.publication());
        assertEquals(new DataCiteRecord.Publication("publicationYear", "1998"), rows.getLast().publication());
        assertNull(rows.get(1).publication());
        assertNull(rows.get(1).landingPage());
        assertTrue(rows.get(1).repositoryId().isEmpty());
        assertThrows(UnsupportedOperationException.class, first.titles()::clear);
    }

    /** published 的年月日、年月、仅年和带时区时间都逐字保留，年份后备不能覆盖它。
     * @param raw 发布方的实际精度 */
    @ParameterizedTest
    @ValueSource(strings = {"2020-02-29", "2020-02", "2020", "2020-02-29T09:30:12Z"})
    void preservesPublishedPrecision(String raw) throws IOException {
        var record = first();
        var attributes = (ObjectNode) record.get("attributes");
        attributes.remove("dates");
        attributes.put("published", raw);
        assertEquals(new DataCiteRecord.Publication("published", raw), read(record).publication());
    }

    /** 多个日期中只读首个有效 Issued，若该值只有年，服务提供的另一个完整日期不会改变原精度。 */
    @Test
    void prefersTheOriginalIssuedValue() throws IOException {
        var record = first();
        var attributes = (ObjectNode) record.get("attributes");
        attributes.put("published", "1999-01-01");
        var dates = attributes.putArray("dates");
        dates.addObject().put("dateType", "Created").put("date", "1995-08-16");
        dates.addObject().put("dateType", "Issued").putNull("date");
        dates.addObject().put("dateType", "Issued").put("date", "1999");
        assertEquals(new DataCiteRecord.Publication("dates[Issued]", "1999"), read(record).publication());
    }

    /** 键缺失、null、空数组以及数组内空白／空值都能形成无描述的有效候选。
     * @param variant 要替换的 JSON 形状，missing 表示删键 */
    @ParameterizedTest
    @ValueSource(strings = {"missing", "null", "[]", "[{\"description\":\"　\"},{\"description\":null}]"})
    void keepsRowsWithoutAnyDescription(String variant) throws IOException {
        var record = first();
        var attributes = (ObjectNode) record.get("attributes");
        if (variant.equals("missing")) {
            attributes.remove("descriptions");
        } else {
            attributes.set("descriptions", JSON.readTree(variant));
        }
        assertTrue(read(record).descriptions().isEmpty());
    }

    /** 在正确类型的空数组和非负计数同时出现时识别空结果。 */
    @Test
    void acceptsARealEmptyPage() throws IOException {
        var page = parser.parse("{\"data\":[],\"meta\":{\"total\":0,\"page\":1},\"links\":{\"next\":null}}", WINDOW);
        assertEquals(0L, page.total());
        assertTrue(page.records().isEmpty() && page.skipped().isEmpty());
        assertFalse(page.hasNext());
    }

    /** 用真实 HTTP 可能携带的错误页、畸形 JSON 和矛盾的首页信号验证整页错误。
     * @param body 待拒绝的完整或截断响应 */
    @ParameterizedTest
    @ValueSource(strings = {"", "null", "{\"data\":", "{\"errors\":[{}]}",
            "{\"data\":[],\"errors\":[],\"meta\":{\"total\":0}}", "{\"data\":{},\"meta\":{\"total\":0}}",
            "{\"data\":[]}", "{\"data\":[],\"meta\":{\"total\":\"0\"}}", "{\"data\":[],\"meta\":{\"total\":-1}}",
            "{\"data\":[],\"meta\":{\"total\":1}}", "{\"data\":[],\"meta\":{\"total\":0,\"page\":2}}",
            "{\"data\":[],\"meta\":{\"total\":0},\"links\":{\"next\":false}}",
            "{\"data\":[],\"meta\":{\"total\":0}} {}", "{\"data\":[],\"data\":[],\"meta\":{\"total\":0}}"})
    void rejectsInvalidPagesInsteadOfReportingZero(String body) {
        assertThrows(IOException.class, () -> parser.parse(body, WINDOW));
    }

    /** 对照页容量和实际数组长度，平台一次回送第 26 条时拒绝整页。 */
    @Test
    void rejectsOversizedArray() {
        var root = JSON.createObjectNode();
        root.putObject("meta").put("total", 26);
        var data = root.putArray("data");
        for (int i = 0; i < 26; i++) {
            data.addObject();
        }
        assertThrows(IOException.class, () -> parser.parse(root.toString(), WINDOW));
    }

    /** 仅相差一个毫秒、缺少偏移或缺少时间的 created 都不满足发现条件。
     * @param value 不能通过本次时间校验的值 */
    @ParameterizedTest
    @ValueSource(strings = {"2026-11-25T00:00:00.122Z", "2026-12-02T00:00:00.124Z", "2026-12-01", ""})
    void checksCreatedEvenWhenRegisteredFallsInside(String value) throws IOException {
        var record = first();
        ((ObjectNode) record.get("attributes")).put("created", value).put("registered", "2026-11-28T12:00:00Z");
        assertSkipped(record, "attributes.created");
    }

    /** 出版者和 DOI 都包含 Zenodo 时仍优先核对账户，缺账户时只接受精确页面主机。
     * @param account 仓储关系中的账户或空值
     * @param url 可能具有误导性子域、路径或查询的 URL
     * @param expected 应否计入本页的可能重叠 */
    @ParameterizedTest
    @CsvSource({"cern.zenodo, https://repository.example/a, true",
            "'', https://ZENODO.org/records/a, true", "'', https://www.zenodo.org/records/a, true",
            "'', https://zenodo.org.example/zenodo.org, false", "'', https://zenodo.org@archive.example/a, false",
            "example.archive, https://zenodo.org/records/a, false"})
    void identifiesPossibleZenodoRowsUsingRepositoryEvidence(String account, String url, boolean expected)
            throws IOException {
        var record = first();
        record.put("id", "10.5281/zenodo.synthetic");
        var attributes = (ObjectNode) record.get("attributes");
        attributes.remove("doi");
        attributes.put("publisher", "Zenodo").put("source", "zenodo").put("url", url);
        ((ObjectNode) record.at("/relationships/client/data")).put("id", account);
        assertEquals(expected, read(record).possiblyZenodo());
    }

    /** 一条资源给出两个不同 DOI 时应报告冲突。顶层身份缺失也要给出诊断。 */
    @Test
    void rejectsAbsentOrContradictoryResourceId() throws IOException {
        var record = first();
        record.put("id", "10.99999/other");
        assertSkipped(record, "attributes.doi");
        record.remove("id");
        assertSkipped(record, "id");
    }

    /** 错误的多值字段、无标题和伪页面地址分别给出记录级原因。
     * @param field 被替换的属性
     * @param json 该属性的错误输入 */
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"titles|[]", "descriptions|{}", "descriptions|[false]",
            "descriptions|[{\"description\":12}]", "url|\"file:///local\""})
    void diagnosesUnusableMetadata(String field, String json) throws IOException {
        var record = first();
        ((ObjectNode) record.get("attributes")).set(field, JSON.readTree(json));
        assertSkipped(record, field);
    }

    /** @param record 本例预期有效的一条资源
     * @return 经正式解析器映射的唯一有效项
     * @throws IOException 整页无法读取 */
    private DataCiteRecord read(ObjectNode record) throws IOException {
        var result = parser.parse(single(record), WINDOW);
        assertTrue(result.skipped().isEmpty(), result.skipped().toString());
        return result.records().getFirst();
    }

    /** 核对只有本条被跳过，且诊断可定位到原数组序号与输入字段。
     * @param record 本例的错误资源
     * @param field 诊断需出现的字段名
     * @throws IOException 整页读取失败 */
    private void assertSkipped(ObjectNode record, String field) throws IOException {
        var result = parser.parse(single(record), WINDOW);
        assertTrue(result.records().isEmpty());
        assertEquals(1, result.skipped().size());
        assertTrue(result.skipped().getFirst().startsWith("第 1 条："));
        assertTrue(result.skipped().getFirst().contains(field), result.skipped().toString());
    }
}
