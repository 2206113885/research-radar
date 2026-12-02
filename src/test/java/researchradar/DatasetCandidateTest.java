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
        assertFalse(DoiIdentity.same("", ""));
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
