/*
 * 控制台模块：组装模拟数据，用 DatasetCatalog 管理记录并输出。MainTest 检查入口和展示格式。
 */
package researchradar;

import java.net.URI;
import java.time.LocalDate;
import researchradar.model.Dataset;
import researchradar.model.DatasetCatalog;

/**
 * Research Radar 的命令行入口。这里决定演示哪些数据、用什么标签展示；
 * 领域类只关心一条记录本身，因此修改界面文字只需调整入口一侧。
 */
public final class Main {
    /** 入口只使用静态方法，隐藏构造方法可以避免创建无用途的 Main 对象。 */
    private Main() {
    }

    /**
     * 将三条本地模拟记录加入同一目录，依次打印模拟声明、记录详情和总数。
     * @param args JVM 传入的命令行参数，本版使用固定示例
     */
    public static void main(String[] args) {
        DatasetCatalog catalog = new DatasetCatalog();
        // 每次先构造一条完整记录，再把引用交给目录。日期和地址都是本地创建的值。
        catalog.add(new Dataset(
                "DEMO-001",
                "代码审查评论样本",
                "用于演示的虚构记录，描述一次代码审查中的评论。",
                "本地模拟目录",
                LocalDate.of(2026, 12, 1),
                URI.create("https://example.org/datasets/demo-001")
        ));
        catalog.add(new Dataset(
                "DEMO-002",
                "构建日志样本",
                "用于演示的虚构记录，描述一次持续集成构建的日志。",
                "本地模拟目录",
                LocalDate.of(2026, 12, 1),
                URI.create("https://example.org/datasets/demo-002")
        ));
        catalog.add(new Dataset(
                "DEMO-003",
                "缺陷报告样本",
                "用于演示的虚构记录，描述一次缺陷报告的处理经过。",
                "本地模拟目录",
                LocalDate.of(2026, 12, 2),
                URI.create("https://example.org/datasets/demo-003")
        ));

        // 声明放在记录之前，读者看到标题和链接时就知道它们属于模拟样例。
        System.out.println("Research Radar V0.0.2 | 模拟数据");
        // 增强 for 取得一次快照，再用迭代器逐项取出引用，复用同一个格式化方法。
        for (Dataset dataset : catalog.getDatasets()) {
            System.out.println(formatDataset(dataset));
        }
        System.out.println("数据集总数：" + catalog.size());
    }

    /**
     * 按固定顺序将六项信息排成多行文字。包内测试可以直接检查结果。
     * @param dataset 已构造的数据集记录
     * @return 带中文标签的详情文本，末行没有行尾换行符
     * @throws NullPointerException 传入空引用，无法读取字段时抛出
     */
    static String formatDataset(Dataset dataset) {
        // 每一行通过 getter 读取字段。连接日期和 URI 时 Java 会使用它们的字符串表示。
        // join 只在相邻行之间插入当前系统的换行符；最终输出的行尾由 println 补上。
        return String.join(System.lineSeparator(),
                "ID：" + dataset.getId(),
                "标题：" + dataset.getTitle(),
                "描述：" + dataset.getDescription(),
                "数据来源：" + dataset.getSource(),
                "发布日期：" + dataset.getPublicationDate(),
                "数据集链接：" + dataset.getLink());
    }
}
