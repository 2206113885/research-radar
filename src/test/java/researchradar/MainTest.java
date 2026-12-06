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
        testFilteredOutput();
        testInvalidArguments();
        System.out.println("MainTest 通过（六项字段、模拟声明、全部记录、关键词筛选、零命中与用法提示）");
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
        String expected = """
                Research Radar V0.4.10.2 | 模拟数据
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
        checkOutput(expected);
    }

    /**
     * 从用户视角核对一次描述命中和一次零命中，包括关键词回显、详情与两种计数。
     * @throws AssertionError 输出中出现额外记录、漏行或错误的计数时抛出
     */
    private static void testFilteredOutput() {
        String expected = """
                Research Radar V0.4.10.2 | 模拟数据
                关键词：持续集成
                匹配数量：1
                ID：DEMO-002
                标题：构建日志样本
                描述：用于演示的虚构记录，描述一次持续集成构建的日志。
                数据来源：本地模拟目录
                发布日期：2026-12-01
                数据集链接：https://example.org/datasets/demo-002
                数据集总数：3
                """;
        checkOutput(expected, "  持续集成  ");
        checkOutput("""
                Research Radar V0.4.10.2 | 模拟数据
                关键词：海洋
                匹配数量：0
                没有匹配的数据集。
                数据集总数：3
                """, "海洋");
    }

    /**
     * 空串、纯空白及多个实参都应只显示用法。完整输出比较也能检出提示后意外继续打印。
     * @throws AssertionError 任一路径输出与用法说明不符时抛出
     */
    private static void testInvalidArguments() {
        String usage = """
                用法：java -jar target/research-radar-0.4.10.2-all.jar [关键词 | --save-demo | --list-saved | --fetch-zenodo | --scan-zenodo | --scan-datacite | --preview-sources | --scan-sources-preview | --scan-sources | --scan-sources-db | --scan-arxiv | --scan-github | --scan-huggingface | --scan-console | --list-candidates | --import-legacy | --db-check | --db-init | --db-import-history | --db-list | --db-upgrade | --db-list-runs | --db-run <run-id> | --db-recover-report <run-id>]
                不传参数展示全部记录；筛选时请传入一个非空白关键词。
                """;
        checkOutput(usage, "");
        checkOutput(usage, "　 \t");
        checkOutput(usage, "代码", "审查");
    }

    /**
     * 逐行比对真实入口输出，忽略操作系统换行符的区别。
     * @param expected 测试独立列出的预期输出
     * @param args 要传给入口的参数
     * @throws AssertionError 实际行内容或顺序不符时抛出
     */
    private static void checkOutput(String expected, String... args) {
        String actual = captureOutput(args);
        if (!expected.lines().toList().equals(actual.lines().toList())) {
            throw new AssertionError("入口输出与预期不符，实际得到：" + System.lineSeparator() + actual);
        }
    }

    /**
     * 临时把标准输出重定向到内存，调用真实入口并恢复原输出流。
     * @param args 模拟启动器传入的参数，省略时得到长度为零的数组
     * @return 按 UTF-8 解码的完整控制台输出
     */
    private static String captureOutput(String... args) {
        // System.out 是整个进程共用的输出流。先保存引用，测试结束后终端仍需使用原来的流。
        PrintStream original = System.out;
        // ByteArrayOutputStream 在内存中收集字节。PrintStream 负责把 println 的文字编码为 UTF-8。
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PrintStream capture = new PrintStream(bytes, true, StandardCharsets.UTF_8)) {
            try {
                // setOut 让入口的 println 写入 capture。直接调用真实入口才能检查它打印的声明。
                System.setOut(capture);
                Main.main(args);
            } finally {
                // 即使入口抛出异常，也先恢复原流。外层 try 随后只关闭本测试创建的流。
                System.setOut(original);
            }
        }
        // 按写入时相同的编码读回完整输出。
        return bytes.toString(StandardCharsets.UTF_8);
    }
}
