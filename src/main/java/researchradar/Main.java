/*
 * 控制台模块：组装模拟数据，用 DatasetCatalog 管理记录，按参数调用 DatasetFilter 并输出。MainTest 检查入口和展示格式。
 */
package researchradar;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import researchradar.filter.DatasetFilter;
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
     * 按启动参数展示全部记录或筛选结果。无效输入只打印用法，随后返回。
     * @param args Java 启动器传入的参数，每个数组元素对应主类名后的一个参数
     */
    public static void main(String[] args) {
        // 数组长度决定运行方式。只有恰好一个参数时才读取 args[0]。
        if (args.length > 1 || (args.length == 1 && args[0].isBlank())) {
            System.out.println("用法：java -cp out/main researchradar.Main [关键词]");
            System.out.println("不传参数展示全部记录；筛选时请传入一个非空白关键词。");
            return;
        }

        DatasetCatalog catalog = createDemoCatalog();
        List<Dataset> records = catalog.getDatasets();
        System.out.println("Research Radar V0.0.3 | 模拟数据");
        if (args.length == 1) {
            String keyword = args[0].strip();
            // 保留用户输入的大小写用于回显，匹配时使用的小写形式由筛选器管理。
            System.out.println("关键词：" + keyword);
            records = new DatasetFilter(keyword).filter(records);
            System.out.println("匹配数量：" + records.size());
            if (records.isEmpty()) {
                System.out.println("没有匹配的数据集。");
            }
        }

        // 两种展示方式共用详情格式。目录保存全部记录，筛选后仍能从中读到原总数。
        for (Dataset dataset : records) {
            System.out.println(formatDataset(dataset));
        }
        System.out.println("数据集总数：" + catalog.size());
    }

    /**
     * 按演示顺序构建三条本地模拟记录，供两种运行方式共用。
     * @return 本次运行独立使用的内存目录
     */
    private static DatasetCatalog createDemoCatalog() {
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

        return catalog;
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
