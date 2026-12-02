/*
 * 筛选模块：本地模拟目录、Zenodo 和 DataCite 使用相同的标题或描述子串规则，并可取回命中原因。
 */
package researchradar.filter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;
import researchradar.model.Dataset;

/**
 * 封装一个或多个关键词的 OR 条件，可以对不同列表重复使用。
 * 筛选器只读文本。即使两个来源对发布日期的表示不同，也能共享同一组比较规则。
 */
public final class DatasetFilter {
    /** 键是用于比较的小写词，值是首次原文。按首次出现顺序迭代，只在构造时写入。 */
    private final Map<String, String> keywords = new LinkedHashMap<>();

    /** 一次输入中的一条命中和全部命中原因，供扫描分别统计记录和关键词。
     * @param dataset 输入中的原对象
     * @param keywords 实际命中的原文关键词，按词表顺序排列 */
    public record Match(Dataset dataset, List<String> keywords) {
        /** 复制原因列表，让调用方取得独立的只读快照。
         * @param dataset 命中的原对象
         * @param keywords 该对象的关键词清单 */
        public Match {
            keywords = List.copyOf(keywords);
        }
    }

    /**
     * 建立关键词筛选条件。
     * @param keyword 用户输入的中英文关键词，允许两端带空白
     * @throws IllegalArgumentException 输入为 null、空串或纯空白时抛出
     */
    public DatasetFilter(String keyword) {
        // singletonList 允许把 null 交给统一的参数校验，保留原单关键词构造方法的异常约定。
        this(Collections.singletonList(keyword));
    }

    /** 从多个短语创建筛选器，调用后修改输入列表不会影响本次条件。
     * @param keywords 依次启用的关键词，大小写重复时保留首次拼写
     * @return 固定条件的筛选器
     * @throws IllegalArgumentException 列表为空、为 null 或包含无效关键词 */
    public static DatasetFilter forKeywords(List<String> keywords) {
        return new DatasetFilter(keywords);
    }

    /** 将输入整理为有序的 OR 条件，单词入口与多词入口共用这条路径。
     * @param phrases 至少含一个非空白关键词的列表
     * @throws IllegalArgumentException 缺少有效输入 */
    private DatasetFilter(List<String> phrases) {
        if (phrases == null || phrases.isEmpty()) {
            throw new IllegalArgumentException("至少需要一个关键词");
        }
        for (String phrase : phrases) {
            if (phrase == null || phrase.isBlank()) {
                throw new IllegalArgumentException("关键词必须包含非空白字符");
            }
            String original = phrase.strip();
            keywords.putIfAbsent(original.toLowerCase(Locale.ROOT), original);
        }
    }

    /** @return 启用的关键词原文快照，平台请求与报告使用同一顺序 */
    public List<String> keywords() {
        return List.copyOf(keywords.values());
    }

    /**
     * 两个字段各折叠一次大小写，再按词表顺序逐词做连续子字符串匹配。
     * 缺失描述在 Dataset 中是空串，所有关键词均非空，此时只有标题可能命中。
     * @param dataset 待判断的有效数据集
     * @return 命中的关键词快照，同一词命中两个字段也只出现一次
     * @throws NullPointerException 数据集为 null
     */
    public List<String> matchingKeywords(Dataset dataset) {
        return matchingKeywords(List.of(dataset.getTitle()), List.of(dataset.getDescription()));
    }

    /** 在每一个原始标题和每一段描述内部独立匹配，避免跨数组元素拼出不存在的短语。
     * @param titles 候选的全部标题文本
     * @param descriptions 候选的全部描述文本，缺失时传空列表
     * @return 命中的关键词，只保留首次拼写，按照配置顺序每词出现一次 */
    public List<String> matchingKeywords(List<String> titles, List<String> descriptions) {
        var texts = Stream.concat(titles.stream(), descriptions.stream())
                .map(text -> text.toLowerCase(Locale.ROOT)).toList();
        List<String> reasons = new ArrayList<>();
        for (var entry : keywords.entrySet()) {
            if (texts.stream().anyMatch(text -> text.contains(entry.getKey()))) {
                reasons.add(entry.getValue());
            }
        }
        return List.copyOf(reasons);
    }

    /**
     * 按输入顺序收集标题或描述中包含关键词的记录。
     * @param datasets 待筛选的列表，列表及元素均须非 null
     * @return 只读结果列表，元素为输入中的原对象，无命中时列表为空
     * @throws NullPointerException 列表或其中的元素为 null 时抛出
     */
    public List<Dataset> filter(List<Dataset> datasets) {
        return findMatches(datasets).stream().map(Match::dataset).toList();
    }

    /** 按输入顺序筛选并保留每条记录的原因，供报告在同一批结果上计算交叉命中。
     * @param datasets 待筛选的记录，列表和元素都须非 null
     * @return 每条命中的输入对应一个结果，跨页重复输入仍可送往存储判重
     * @throws NullPointerException 列表或其中的元素为 null */
    public List<Match> findMatches(List<Dataset> datasets) {
        List<Match> matches = new ArrayList<>();
        for (Dataset dataset : datasets) {
            List<String> reasons = matchingKeywords(dataset);
            if (!reasons.isEmpty()) {
                matches.add(new Match(dataset, reasons));
            }
        }
        return List.copyOf(matches);
    }
}
