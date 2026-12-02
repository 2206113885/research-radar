/*
 * 筛选模块的独立测试：把已知的 Dataset 列表交给 DatasetFilter，核对结果及输入目录。
 */
package researchradar.filter;

import java.net.URI;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import researchradar.model.Dataset;
import researchradar.model.DatasetCatalog;

/** 通过筛选器的公开方法检查匹配、顺序、地区设置与输入边界。 */
public final class DatasetFilterTest {
    /** 只需运行静态测试入口。 */
    private DatasetFilterTest() {
    }

    /**
     * 用独立样例验证筛选契约，任何检查失败都会中止测试。
     * @param args 测试无需命令行参数
     * @throws AssertionError 实际行为与预期不一致时抛出
     */
    public static void main(String[] args) {
        Dataset first = record("C", "INDEX 构建", "扫描代码");
        Dataset middle = record("A", "缺陷报告", "复现过程");
        Dataset last = record("B", "日志样本", "记录 Index 构建时间");
        DatasetCatalog catalog = new DatasetCatalog();
        catalog.add(first);
        catalog.add(middle);
        catalog.add(last);
        List<Dataset> snapshot = catalog.getDatasets();

        // 分别使用仅在标题、仅在描述中出现的中文子串。全角空格和制表符都应去除。
        check(new DatasetFilter("　陷报\t").filter(snapshot), List.of(middle), "中文标题");
        check(new DatasetFilter("构建时").filter(snapshot), List.of(last), "中文描述");
        check(new DatasetFilter("构建").filter(snapshot), List.of(first, last), "跨字段的输入顺序");
        check(new DatasetFilter("测试来源").filter(snapshot), List.of(), "来源不参与匹配");
        check(new DatasetFilter("构建").filter(List.of()), List.of(), "空输入列表");

        // 一个可修改的输入含双字段命中和未命中两种记录，能暴露就地删除、重复追加或结果可写。
        Dataset both = record("D", "构建", "构建耗时");
        List<Dataset> mutable = new ArrayList<>(List.of(middle, both));
        List<Dataset> result = new DatasetFilter("构建").filter(mutable);
        check(result, List.of(both), "同条记录双字段命中");
        check(mutable, List.of(middle, both), "可修改输入的成员和顺序");
        try {
            result.clear();
            throw new AssertionError("筛选结果允许调用方修改");
        } catch (UnsupportedOperationException expected) {
            check(result, List.of(both), "拒绝清空后的筛选结果");
        }

        // 土耳其语把大写 I 转为无点的 ı。用不同大小写分别检验文本和关键词两侧的转换。
        Locale original = Locale.getDefault();
        Locale display = Locale.getDefault(Locale.Category.DISPLAY);
        Locale format = Locale.getDefault(Locale.Category.FORMAT);
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"));
            check(new DatasetFilter("index").filter(snapshot), List.of(first, last), "英文标题及描述");
            Dataset lowercase = record("D", "索引", "index");
            check(new DatasetFilter(" INDEX ").filter(List.of(lowercase)), List.of(lowercase), "大写关键词");
        } finally {
            // 全局 setDefault 会一起重置两个分类。先还原总默认值，再还原可能各自不同的分类值。
            Locale.setDefault(original);
            Locale.setDefault(Locale.Category.DISPLAY, display);
            Locale.setDefault(Locale.Category.FORMAT, format);
        }

        // List.equals 逐项核对成员与顺序；Dataset 沿用对象身份比较，可发现记录被替换。
        check(snapshot, List.of(first, middle, last), "原快照");
        check(catalog.getDatasets(), snapshot, "筛选后的目录");
        for (String invalid : new String[]{null, "", "　 \t\n"}) {
            expectInvalidKeyword(invalid);
        }
        System.out.println("DatasetFilterTest 通过（双字段匹配、语言环境、顺序、空结果、非法关键词、输入保护和只读结果）");
    }

    /**
     * 用固定的无关字段构造输入，让调用处只需列出每条记录的区别。
     * @param id 测试标识
     * @param title 测试标题
     * @param description 测试描述
     * @return 一条具有指定文本的不可变记录
     */
    private static Dataset record(String id, String title, String description) {
        return new Dataset(id, title, description, "测试来源", LocalDate.of(2026, 12, 2),
                URI.create("https://example.org/test"));
    }

    /**
     * 在构造对象时检查非法输入，构造成功意味着筛选器接受了错误的条件。
     * @param keyword 待拒绝的关键词
     * @throws AssertionError 构造方法接受了该输入时抛出
     */
    private static void expectInvalidKeyword(String keyword) {
        try {
            new DatasetFilter(keyword);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("筛选器接受了非法关键词：" + keyword);
    }

    /**
     * 比较整个列表，使漏选、多选或顺序变化都能触发失败。
     * @param actual 实际列表
     * @param expected 由样例独立确定的预期列表
     * @param scenario 检查场景
     * @throws AssertionError 内容、顺序不符或返回 null 时抛出
     */
    private static void check(List<Dataset> actual, List<Dataset> expected, String scenario) {
        if (!expected.equals(actual)) {
            throw new AssertionError(scenario + "的记录或顺序不符");
        }
    }
}
