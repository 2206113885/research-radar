/*
 * 控制台模块的回归测试：用独立输入检查单条记录的展示，并捕获 Main.main 的完整输出。
 * 使用与 Main 相同的包名，可以直接调用包内可见的格式化方法。
 */
package researchradar;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import researchradar.model.Dataset;

/** 分别验证格式化方法和入口，让字段串位、模拟声明遗漏等错误都能被发现。 */
public final class MainTest {
    /** 测试通过静态入口运行，无须构造测试对象。 */
    private MainTest() {
    }

    /**
     * 先验证独立输入的展示，再运行实际入口检查用户会看到的内容。
     * @param args JVM 传入的参数，此测试无需额外输入
     * @throws AssertionError 标签、值、顺序或换行与预期不一致时抛出
     */
    public static void main(String[] args) {
        testFormatDataset();
        testConsoleOutput();
        System.out.println("MainTest 通过（六项字段、模拟声明、三条记录的顺序和总数）");
    }

    /**
     * 用与演示不同的记录检查字段值、顺序和换行，保留 V0.0.1 的格式测试。
     * @throws AssertionError 格式化结果与预期文本不一致时抛出
     */
    private static void testFormatDataset() {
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
    }

    /**
     * 把入口的标准输出引到内存，再逐行核对声明、三条记录和总数。
     * @throws AssertionError 入口少打印、多打印或打印了与演示约定不同的内容时抛出
     */
    private static void testConsoleOutput() {
        // System.out 是整个进程共用的输出流。先保存引用，测试结束后终端仍需使用原来的流。
        PrintStream original = System.out;
        // ByteArrayOutputStream 在内存中收集字节。PrintStream 负责把 println 的文字编码为 UTF-8。
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            try {
                // setOut 让入口的 println 写入 capture。直接调用真实入口才能检查它打印的声明。
                System.setOut(capture);
                Main.main(new String[0]);
            } finally {
                // 即使入口抛出异常，也先恢复原流。外层 try 随后只关闭本测试创建的流。
                System.setOut(original);
            }
        }
        // 按写入时相同的编码读回。预期由测试独立列出，避免用被测方法生成自己的答案。
        String actual = bytes.toString(StandardCharsets.UTF_8);
        String expected = """
                Research Radar V0.0.2 | 模拟数据
                ID：DEMO-001
                标题：代码审查评论样本
                描述：用于演示的虚构记录，描述一次代码审查中的评论。
                数据来源：本地模拟目录
                发布日期：2026-12-01
                数据集链接：https://example.org/datasets/demo-001
                ID：DEMO-002
                标题：构建日志样本
                描述：用于演示的虚构记录，描述一次持续集成构建的日志。
                数据来源：本地模拟目录
                发布日期：2026-12-01
                数据集链接：https://example.org/datasets/demo-002
                ID：DEMO-003
                标题：缺陷报告样本
                描述：用于演示的虚构记录，描述一次缺陷报告的处理经过。
                数据来源：本地模拟目录
                发布日期：2026-12-02
                数据集链接：https://example.org/datasets/demo-003
                数据集总数：3
                """;
        // lines() 识别不同系统的行尾；列表相等要求每一行的内容及顺序都相同。
        if (!expected.lines().toList().equals(actual.lines().toList())) {
            throw new AssertionError("入口输出与预期不符，实际得到：" + System.lineSeparator() + actual);
        }
    }
}
