/*
 * 本地存储与命令行的集成测试：在临时目录中运行 DatasetStore 和真实 Main 子进程，
 * 独立检查恢复后的字段、磁盘字节、命令退出码及面向用户的统计。
 */
package researchradar.store;

import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import researchradar.Main;
import researchradar.model.Dataset;

/** 对同一文件反复创建存储实例，使跨次读取只能从文件恢复状态。 */
public final class DatasetStoreTest {
    /** 测试只有静态入口。 */
    private DatasetStoreTest() {}

    /**
     * 创建一次性目录并依次验证存储和控制台，在成功或失败后清理目录。
     * @param args 无需参数
     * @throws Exception 测试环境或受测操作发生意外错误
     * @throws AssertionError 实际结果偏离预期
     */
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("radar-test-");
        try {
            testRoundTripAndFailure(root.resolve("历史.properties"));
            testCli(root);
        } finally {
            deleteTestDirectory(root);
        }
        System.out.println("DatasetStoreTest 通过（六字段往返、顺序、联合身份、写入失败、锁冲突、跨进程保存、损坏保护）");
    }

    /**
     * 清理本组测试创建的整棵临时目录树。遍历默认不跟随符号链接。
     * @param root 调用者专为本次测试新建的根目录
     * @throws IOException 枚举或删除失败
     */
    static void deleteTestDirectory(Path root) throws IOException {
        // 先关闭目录遍历流，再按子项在前的顺序删除；所有路径均来自本次临时目录。
        List<Path> paths;
        try (Stream<Path> tree = Files.walk(root)) {
            paths = tree.sorted(Comparator.reverseOrder()).toList();
        }
        for (Path path : paths) {
            Files.delete(path);
        }
    }

    /**
     * 保存两个同 ID 异来源对象，再尝试覆盖首条并追加新条，逐字段核对顺序和原文。
     * @param file 临时目录内的新历史路径
     * @throws IOException 正常读写发生错误
     */
    private static void testRoundTripAndFailure(Path file) throws IOException {
        DatasetStore store = new DatasetStore(file);
        check(store.load().size() == 0 && Files.notExists(file), "缺失文件应返回空目录且不创建文件");
        Dataset first = new Dataset(" 00:7 ", "  工程😀 #!:=  ", "第一行\r\n第二行\t\\结尾  ",
                " 来源甲 ", LocalDate.of(2024, 2, 29), URI.create("https://example.org/中文?q=a%20b#frag"));
        Dataset other = new Dataset(first.getId(), "第二个来源", "另一条描述", "来源乙",
                LocalDate.of(2025, 1, 31), URI.create("urn:example:two"));
        Dataset later = new Dataset(first.getId(), "后来的标题", "后来的描述", first.getSource(),
                LocalDate.of(2026, 1, 1), URI.create("urn:example:later"));
        Dataset last = new Dataset("001", "最后发现", "末条", first.getSource(),
                LocalDate.of(2026, 2, 1), URI.create("urn:example:last"));

        DatasetStore.SaveResult initial = store.mergeAndSave(List.of(first, other, later));
        check(initial.added() == 2 && initial.duplicates() == 1 && initial.total() == 2
                        && initial.newDatasets().equals(List.of(first, other)),
                "同批重复及不同来源同 ID 的计数");
        try {
            initial.newDatasets().clear();
            throw new AssertionError("保存结果中的新增清单竟然可以修改");
        } catch (UnsupportedOperationException expectedFailure) {
            check(initial.added() == 2, "只读清单应保留此次保存的新增数");
        }
        DatasetStore reopened = new DatasetStore(file);
        DatasetStore.SaveResult next = reopened.mergeAndSave(List.of(later, last));
        check(next.added() == 1 && next.duplicates() == 1 && next.total() == 3
                        && next.newDatasets().equals(List.of(last)),
                "跨次合并的新增和重复计数");
        List<Dataset> saved = new DatasetStore(file).load().getDatasets();
        check(saved.size() == 3, "重新读取三条记录");
        List<Dataset> expected = List.of(first, other, last);
        for (int i = 0; i < expected.size(); i++) {
            // 字段由不同对象承载，不能用引用相等来判断序列化是否保真。
            Dataset a = expected.get(i);
            Dataset b = saved.get(i);
            check(a.getId().equals(b.getId()) && a.getTitle().equals(b.getTitle())
                    && a.getDescription().equals(b.getDescription()) && a.getSource().equals(b.getSource())
                    && a.getPublicationDate().equals(b.getPublicationDate())
                    && a.getLink().toString().equals(b.getLink().toString()), "记录 " + i + " 的六字段或顺序");
        }

        // 孤立的高代理项可以存入 Java String，却无法编码为 UTF-8。这能稳定触发真实写入异常，
        // 无需依赖操作系统能否用 chmod 限制当前用户。旧文件用字节比较，能发现截断或重写。
        byte[] original = Files.readAllBytes(file);
        Dataset invalid = new Dataset("new", "无效字符\uD800", "描述", "测试", last.getPublicationDate(), last.getLink());
        try {
            store.mergeAndSave(List.of(invalid));
            throw new AssertionError("非法 UTF-8 输入竟然保存成功");
        } catch (java.nio.charset.CharacterCodingException expectedFailure) {
            check(Arrays.equals(original, Files.readAllBytes(file)), "编码失败后旧文件应逐字节相同");
        }
        try (Stream<Path> siblings = Files.list(file.getParent())) {
            check(siblings.noneMatch(path -> path.toString().endsWith(".tmp")), "失败后应清理临时文件");
        }

        // 模拟本 JVM 中已有写入者占有相同锁，第二次保存必须报告冲突并保留原文件。
        try (FileChannel channel = FileChannel.open(file.resolveSibling(file.getFileName() + ".lock"),
                StandardOpenOption.WRITE); FileLock held = channel.lock()) {
            check(held.isValid(), "测试应持有有效的写锁");
            try {
                store.mergeAndSave(List.of(last));
                throw new AssertionError("已有写入者仍覆盖了文件");
            } catch (IOException busy) {
                check(busy.getMessage().contains("正在保存") && Arrays.equals(original, Files.readAllBytes(file)),
                        "锁冲突应明确报告并保留历史");
            }
        }
    }

    /**
     * 在隔离的工作目录启动多个 Java 进程，验证持久化、只读查询和损坏历史的错误路径。
     * @param root 子进程的临时工作目录
     * @throws Exception 子进程启动、测试文件读写或等待失败
     */
    private static void testCli(Path root) throws Exception {
        Path file = root.resolve("data/datasets.properties");
        String empty = cli(root, 0, "--list-saved");
        check(empty.contains("数据集总数：0") && Files.notExists(file.getParent()), "列出空历史不应创建目录");
        check(cli(root, 0, "--save-demo").lines().toList().equals(
                List.of("模拟数据合并完成", "新增数量：3", "重复数量：0", "保存后的总数：3")), "首次保存");
        check(cli(root, 0, "--save-demo").lines().toList().equals(
                List.of("模拟数据合并完成", "新增数量：0", "重复数量：3", "保存后的总数：3")), "再次启动后重复保存");
        String listed = cli(root, 0, "--list-saved");
        // 与同一组模拟记录的六字段展示逐行比较；首行分别标注数据来自磁盘或内存。
        check(listed.lines().findFirst().orElseThrow().contains("已保存的记录")
                && listed.lines().skip(1).toList().equals(cli(root, 0).lines().skip(1).toList()), "历史详情和总数");

        // 加入内置演示没有的记录。即使入口误用三条样例代替磁盘详情，此处也能检出。
        Dataset extra = new Dataset("SAVED-4", "仅在磁盘出现", "测试记录", "另一目录",
                LocalDate.of(2026, 1, 2), URI.create("urn:example:saved"));
        new DatasetStore(file).mergeAndSave(List.of(extra));
        List<String> afterAppend = cli(root, 0, "--list-saved").lines().toList();
        check(afterAppend.subList(afterAppend.size() - 7, afterAppend.size()).equals(List.of(
                "ID：SAVED-4", "标题：仅在磁盘出现", "描述：测试记录", "数据来源：另一目录",
                "发布日期：2026-01-02", "数据集链接：urn:example:saved", "数据集总数：4")), "读取磁盘独有的详情");

        // 直接写出有缺陷的输入，不依赖受测代码来定义哪些文件应当有效。
        String valid = Files.readString(file);
        List<String> damaged = List.of("", "count=1\n", "count=-1\n", "count=x\n", "count=0\nextra=1\n",
                "count=0\ncount=0\n", "count=\\u00ZZ\n", valid.replace("2026-12-01", "2026-02-30"),
                valid.replace("https", "bad scheme"), valid.replace("DEMO-002", "DEMO-001"));
        for (String content : damaged) {
            Files.writeString(file, content);
            String error = cli(root, 1, "--save-demo");
            check(error.contains("历史文件格式错误") && !error.contains("合并完成")
                    && Files.readString(file).equals(content), "损坏文件应得到诊断并保留");
        }
        // 读到坏字节和读到目录都是真实 I/O 错误，不能把它们解释成首次运行。
        byte[] malformed = {(byte) 0xFF};
        Files.write(file, malformed);
        check(cli(root, 1, "--save-demo").contains("数据集存储失败")
                && Arrays.equals(malformed, Files.readAllBytes(file)), "非法 UTF-8 历史应保留");
        check(cli(root, 0, "持续集成").contains("匹配数量：1"), "内存筛选应独立于历史文件");
        Files.delete(file);
        Files.createDirectory(file);
        check(cli(root, 1, "--list-saved").contains("数据集存储失败") && Files.isDirectory(file), "目录无法作为历史读取");
    }

    /**
     * 用当前 JDK 和绝对类路径启动真实入口，合并输出流以便同时核对诊断与退出码。
     * @param root 子进程工作目录，确保默认 data 路径只指向临时数据
     * @param status 期望的进程退出码
     * @param args 主类名后的参数
     * @return 子进程的 UTF-8 输出
     * @throws Exception 定位类文件、启动、读取或等待进程失败
     */
    static String cli(Path root, int status, String... args) throws Exception {
        Path classes = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        // Surefire 提供包含 target/classes 及全部项目依赖的绝对类路径。子进程切换到临时目录
        // 之后仍能找到这些类。单独运行旧测试入口时，原有本地命令只需要产品类所在目录。
        String classPath = System.getProperty("surefire.test.class.path", classes.toString());
        ProcessBuilder command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classPath, Main.class.getName());
        command.command().addAll(List.of(args));
        // 输出重定向到临时目录里的文件，等待退出时不会因管道写满而阻塞。
        Path outputFile = root.resolve("cli-output.txt");
        Process process = command.directory(root.toFile()).redirectErrorStream(true)
                .redirectOutput(outputFile.toFile()).start();
        try {
            check(process.waitFor(10, TimeUnit.SECONDS), "命令行子进程在 10 秒内未退出");
            String output = Files.readString(outputFile);
            check(process.exitValue() == status, "退出码应为 " + status + "，实际为 " + process.exitValue()
                    + "，输出为 " + output);
            return output;
        } finally {
            // 中断或超时也应收回子进程，避免测试退出后它继续写入临时目录。
            if (process.isAlive()) {
                process.destroyForcibly();
                check(process.waitFor(10, TimeUnit.SECONDS), "未能终止超时的子进程");
            }
        }
    }

    /**
     * 显式检查布尔条件，运行测试无需启用 JVM 断言开关。
     * @param condition 期望成立的条件
     * @param scenario 用于定位失败的场景
     * @throws AssertionError 条件不成立
     */
    static void check(boolean condition, String scenario) {
        if (!condition) {
            throw new AssertionError(scenario);
        }
    }
}
