/*
 * 多词筛选测试：用小型内存记录核对 OR 的输出、逐条命中原因，以及旧单关键词入口的兼容性。
 */
package researchradar.filter;

import java.net.URI;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import researchradar.model.Dataset;
import static org.junit.jupiter.api.Assertions.*;

/** 直接观察筛选器，不依赖平台查询的分词规则。 */
class MultiKeywordFilterTest {
    /** 不同条目可命中不同词，一条双字段、多词命中的记录在结果中仍只有一次。 */
    @Test
    void matchesEitherFieldAndReportsAllReasonsInConfigurationOrder() {
        List<String> terms = new ArrayList<>(List.of("code review", " 技术债 ", "CODE REVIEW"));
        DatasetFilter filter = DatasetFilter.forKeywords(terms);
        terms.clear(); // 修改调用方的可变列表，已经构造的条件仍须可用。
        Dataset debt = record("3", "技术债务", "观察报告");
        Dataset neither = record("1", "code", "review"); // 两个字段不能跨界组成短语。
        Dataset both = record("4", "技术债与 Code Review", "CODE REVIEW / 技术债");
        Dataset review = record("2", "样本", "a code reviewer");
        List<Dataset> input = new ArrayList<>(List.of(debt, neither, both, review));
        var matches = filter.findMatches(input);
        assertEquals(List.of(debt, both, review), filter.filter(input));
        assertEquals(List.of(List.of("技术债"), List.of("code review", "技术债"), List.of("code review")),
                matches.stream().map(DatasetFilter.Match::keywords).toList());
        assertSame(both, matches.get(1).dataset());
        assertEquals(List.of(debt, neither, both, review), input);
        assertThrows(UnsupportedOperationException.class, matches::clear);
        assertThrows(UnsupportedOperationException.class, matches.get(1).keywords()::clear);
        assertThrows(UnsupportedOperationException.class, filter.keywords()::clear);
    }

    /** 缺描述的记录只能凭标题入选。把“未提供”也设成关键词，可检出展示提示混入筛选的错误。 */
    @Test
    void missingDescriptionsMatchOnlyOnTheTitle() {
        var filter = DatasetFilter.forKeywords(List.of("review", "ci", "未提供"));
        Dataset titleHit = record("3", "CI Review", null);
        Dataset excluded = record("1", "编译记录", "　");
        Dataset literal = record("2", "作者的说明", "未提供");
        // 最后一条作者确实写了这三个字，应保留这项真实命中。顺序与 ID 大小无关。
        assertEquals(List.of(new DatasetFilter.Match(titleHit, List.of("review", "ci")),
                        new DatasetFilter.Match(literal, List.of("未提供"))),
                filter.findMatches(List.of(titleHit, excluded, literal)));
    }

    /** 在土耳其语环境用两种大小写输入，核对词表去重和标题、描述两侧的 Locale.ROOT。 */
    @Test
    void usesLanguageNeutralCaseForDeduplicationAndMatching() {
        Locale original = Locale.getDefault();
        Locale display = Locale.getDefault(Locale.Category.DISPLAY);
        Locale format = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            var filter = DatasetFilter.forKeywords(List.of(" INDEX ", "index", "ci"));
            assertEquals(List.of("INDEX", "ci"), filter.keywords());
            assertEquals(List.of("INDEX", "ci"), filter.matchingKeywords(record("1", "CI", "index")));
        } finally {
            Locale.setDefault(original);
            Locale.setDefault(Locale.Category.DISPLAY, display);
            Locale.setDefault(Locale.Category.FORMAT, format);
        }
    }

    /** 旧构造方法和单元素词表对同一条目给出相同结果，符号与内部空格均按字面比较。 */
    @Test
    void singlePhraseMatchesTheOriginalPublicEntry() {
        var old = new DatasetFilter(" C++  build ");
        var multi = DatasetFilter.forKeywords(List.of(" C++  build "));
        Dataset hit = record("1", "c++  BUILD", "编译器");
        List<Dataset> input = List.of(record("2", "C++ build", "只含一个空格"), hit);
        assertEquals(List.of(hit), old.filter(input));
        assertEquals(old.filter(input), multi.filter(input));
    }

    /** 空列表及无效元素均须拒绝，避免空串作为任意文本的子串命中整批。 */
    @Test
    void rejectsEmptyOrInvalidMultiKeywordInputs() {
        assertThrows(IllegalArgumentException.class, () -> DatasetFilter.forKeywords(null));
        assertThrows(IllegalArgumentException.class, () -> DatasetFilter.forKeywords(List.of()));
        assertThrows(IllegalArgumentException.class, () -> DatasetFilter.forKeywords(List.of("ok", "　")));
        assertThrows(IllegalArgumentException.class, () -> DatasetFilter.forKeywords(Arrays.asList("ok", null)));
    }

    /** 用固定的其余字段构造一个不可变样本，使参与匹配的文本一目了然。
     * @param id 用来区分不同输入的标识
     * @param title 标题文本
     * @param description 描述文本
     * @return 可直接交给筛选器的样本 */
    private static Dataset record(String id, String title, String description) {
        return new Dataset(id, title, description, "Zenodo", LocalDate.of(2026, 12, 1),
                URI.create("https://zenodo.example/records/" + id));
    }
}
