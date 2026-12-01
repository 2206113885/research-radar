/*
 * 筛选模块：供 Main 在展示前按关键词挑选记录。DatasetFilterTest 独立验证匹配规则。
 */
package researchradar.filter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import researchradar.model.Dataset;

/**
 * 表示一次单关键词查询。对象封装固定的匹配条件，可以对不同列表重复使用。
 * 只需通过 Dataset 的读取方法取得文本，因此筛选器无需持有或修改目录。
 */
public final class DatasetFilter {
    /** 用于比较的关键词。构造时统一大小写，每处理一条记录都能复用。 */
    private final String keyword;

    /**
     * 建立关键词筛选条件。
     * @param keyword 用户输入的中英文关键词，允许两端带空白
     * @throws IllegalArgumentException 输入为 null、空串或纯空白时抛出
     */
    public DatasetFilter(String keyword) {
        // 空串是任何字符串的子串，必须先拒绝，否则空输入会命中全部记录。
        if (keyword == null || keyword.isBlank()) {
            throw new IllegalArgumentException("关键词必须包含非空白字符");
        }
        // strip 只去掉两端空白。ROOT 给大小写转换指定与系统语言无关的规则。
        this.keyword = keyword.strip().toLowerCase(Locale.ROOT);
    }

    /**
     * 按输入顺序收集标题或描述中包含关键词的记录。
     * @param datasets 待筛选的列表，列表及元素均须非 null
     * @return 只读结果列表，元素为输入中的原对象，无命中时列表为空
     * @throws NullPointerException 列表或其中的元素为 null 时抛出
     */
    public List<Dataset> filter(List<Dataset> datasets) {
        // 每次调用都有独立的收集列表；增强 for 只读取输入，不删除未命中的元素。
        List<Dataset> matches = new ArrayList<>();
        for (Dataset dataset : datasets) {
            // contains 查找连续子串。|| 短路求值，标题命中时就可以跳过描述。
            if (dataset.getTitle().toLowerCase(Locale.ROOT).contains(keyword)
                    || dataset.getDescription().toLowerCase(Locale.ROOT).contains(keyword)) {
                matches.add(dataset);
            }
        }
        // 复制列表结构即可，Dataset 本身不可变，可以安全地共享引用。
        return List.copyOf(matches);
    }
}
