/*
 * 控制台模块的回归测试：用独立的输入检查 Main 对 Dataset 的展示。
 * 使用与 Main 相同的包名，可以直接调用包内可见的格式化方法。
 */
package researchradar;

import java.net.URI;
import java.time.LocalDate;
import researchradar.model.Dataset;

/** 验证六个标签与相应字段逐行匹配，使展示格式的改动能被发现。 */
public final class MainTest {
    /** 测试通过静态入口运行，无须构造测试对象。 */
    private MainTest() {
    }

    /**
     * 用与演示记录不同的输入检验实际输出是否来自参数对象。
     * @param args JVM 传入的参数，此测试无需额外输入
     * @throws AssertionError 标签、值、顺序或换行与预期不一致时抛出
     */
    public static void main(String[] args) {
        Dataset record = new Dataset("T-02", "提交历史", "三次提交", "测试目录",
                LocalDate.of(2024, 2, 29), URI.create("https://example.org/history"));

        // 预期文本独立写出。若直接调用被测代码生成预期值，就无法发现字段串位。
        String expected = String.join(System.lineSeparator(),
                "ID：T-02", "标题：提交历史", "描述：三次提交", "数据来源：测试目录",
                "发布日期：2024-02-29", "数据集链接：https://example.org/history");
        String actual = Main.formatDataset(record);
        if (!expected.equals(actual)) {
            throw new AssertionError("展示内容不符合预期，实际得到：" + System.lineSeparator() + actual);
        }
        System.out.println("MainTest 通过（六项信息的逐行展示）");
    }
}
