/* 模型测试：用固定原文区分 DOI 名称、出版精度与可变集合的所有权。 */
package researchradar;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

/** 直接检查无需网络即可观察的领域规则。 */
class DatasetCandidateTest {
    /** 包含 Unicode 小写、兼容字符、组合字符及非 BMP 字符，防止误用全 Unicode 折叠。
     * @param left 左侧 DOI 后缀
     * @param right 右侧 DOI 后缀
     * @param same 两个完整名称的预期比较结果 */
    @ParameterizedTest
    @CsvSource({"ABCxyz, abcXYZ, true", "ÅA, Åa, true", "Ä, ä, false", "K, k, false",
            "İ, i, false", "ß, ss, false", "Σ, σ, false", "é, é, false", "🧪A, 🧪a, true"})
    void followsAsciiOnlyEquivalence(String left, String right, boolean same) {
        assertEquals(same, DoiIdentity.same("10.99999/" + left, "10.99999/" + right));
        assertEquals(same, DoiIdentity.key("10.99999/" + left).equals(DoiIdentity.key("10.99999/" + right)));
        assertFalse(DoiIdentity.same("", ""));
    }

    /** 用码点生成控制字符、空白和孤立代理项，避免源码本身含不可见控制字节。
     * @param point 插入 DOI 后缀中间的非法码点 */
    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {0, 10, 32, 127, 159, 160, 0x2028, 0xd800, 0xdfff})
    void rejectsInvalidSuffix(int point) {
        String name = "10.99/a" + Character.toString(point) + "b";
        assertFalse(DoiIdentity.isName(name));
        assertThrows(IllegalArgumentException.class, () -> candidate("id", name, List.of("title"), Instant.EPOCH));
    }

    /** 合法代理对、分解序列、多级前缀及带斜线后缀都保留。 */
    @Test
    void keepsSupplementaryCharactersAndCombiningSequences() {
        assertTrue(DoiIdentity.isName("10.123.45/🧪/é"));
        assertNotEquals(DoiIdentity.key("10.1/é"), DoiIdentity.key("10.1/é"));
    }

    /** 直接调用构造器，验证平台适配器以外的调用者也只能创建可用候选。 */
    @Test
    void enforcesCandidateIdentityAndEvent() {
        var titles = List.of("原始标题");
        assertThrows(IllegalArgumentException.class, () -> candidate(" ", "", titles, Instant.EPOCH));
        assertThrows(NullPointerException.class, () -> candidate("id", null, titles, Instant.EPOCH));
        assertThrows(IllegalArgumentException.class, () -> candidate("id", "", List.of(), Instant.EPOCH));
        assertThrows(IllegalArgumentException.class, () -> candidate("id", "", List.of(" "), Instant.EPOCH));
        assertThrows(NullPointerException.class, () -> candidate("id", "", titles, null));
        assertEquals(" ID ", candidate(" ID ", "", titles, Instant.EPOCH).recordId());
    }

    /** 其余字段使用合法的缺省值，每次只改变待检验的构造参数。
     * @param id 平台 ID
     * @param doi 自身名称
     * @param titles 标题集
     * @param created 创建时间
     * @return 可用的候选或由构造器抛出异常 */
    private DatasetCandidate candidate(String id, String doi, List<String> titles, Instant created) {
        return new DatasetCandidate(DatasetCandidate.Channel.ZENODO, id, doi, titles, List.of(), null,
                created, "", null, "", "", "", List.of());
    }

    /** 日期解析只分类，范围的端点、时区偏移及小数秒全部保留。
     * @param raw 出版字段原文
     * @param expected 合成输入对应的精度 */
    @ParameterizedTest
    @CsvSource({"2020,YEAR", "2020-03,MONTH", "2020-02-29,DAY", "2020-01-02T03:04,DATE_TIME",
            "2020-01-02T03:04:05.000120+08:00,DATE_TIME", "2018/2020-06,RANGE", "2020-02/2020-02-02,RANGE",
            "2023-02-29,UNRECOGNIZED", "in press,UNRECOGNIZED", "2020-13,UNRECOGNIZED",
            "2020-01/2019-12,UNRECOGNIZED", "2020/bad,UNRECOGNIZED", "2020/2021/2022,UNRECOGNIZED",
            "2021-01-01T12:00+08:00/2021-01-01T05:00Z,RANGE"})
    void preservesActualPublicationEvidence(String raw, PublicationDate.Precision expected) {
        assertEquals(new PublicationDate("dates[Issued]", raw, expected), PublicationDate.read("dates[Issued]", raw));
    }

    /** 缺失出版值与有原文但字段含义无效的情况分别表示。 */
    @Test
    void separatesAbsentAndUninterpretableYear() {
        assertNull(PublicationDate.read("published", ""));
        assertEquals(PublicationDate.Precision.UNRECOGNIZED, PublicationDate.read("publicationYear", "2020-03").precision());
    }

    /** 用会被清空的源集合构造候选与整页，核对输入快照及所有对外列表的只读性。 */
    @Test
    void freezesRowsAndPageLists() {
        var text = new ArrayList<>(List.of("样本"));
        var relations = new ArrayList<>(List.of(new DatasetCandidate.VersionRelation("HasVersion", "10.99999/a")));
        var candidate = new DatasetCandidate(DatasetCandidate.Channel.ZENODO, "1", "", text, text, null,
                Instant.EPOCH, "Zenodo", null, "", "", "", relations);
        var rows = new ArrayList<>(List.of(candidate));
        var skipped = new ArrayList<>(List.of("第 2 条"));
        var page = new SourcePage(2, true, false, rows, skipped);
        text.clear();
        relations.clear();
        rows.clear();
        skipped.clear();
        assertEquals(List.of("样本"), candidate.titles());
        assertEquals(List.of("样本"), candidate.descriptions());
        assertEquals(1, candidate.relations().size());
        assertEquals(List.of(candidate), page.candidates());
        assertEquals(2, page.received());
        for (List<?> frozen : List.of(candidate.titles(), candidate.descriptions(), candidate.relations(),
                page.candidates(), page.skipped())) {
            assertThrows(UnsupportedOperationException.class, frozen::clear);
        }
    }
}
