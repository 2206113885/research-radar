/*
 * 控制台模块：组装演示数据并输出。依赖领域类 Dataset，展示格式由 MainTest 验证。
 */
package researchradar;

import java.net.URI;
import java.time.LocalDate;
import researchradar.model.Dataset;

/**
 * Research Radar 的命令行入口。这里决定演示哪份数据、用什么标签展示；
 * 领域类只关心一条记录本身，因此修改界面文字只需调整入口一侧。
 */
public final class Main {
    /** 入口只使用静态方法，隐藏构造方法可以避免创建无用途的 Main 对象。 */
    private Main() {
    }

    /**
     * 创建一份本地模拟记录，在终端展示来源声明和记录详情。
     * @param args JVM 传入的命令行参数，本版使用固定示例
     */
    public static void main(String[] args) {
        // new 调用构造方法。发布日期和链接先转换为各自的值类型，再交给 Dataset。
        Dataset dataset = new Dataset(
                "DEMO-001",
                "代码审查评论样本",
                "用于演示的虚构记录，描述一次代码审查中的评论。",
                "本地模拟目录",
                LocalDate.of(2026, 12, 1),
                URI.create("https://example.org/datasets/demo-001")
        );

        // 声明放在记录之前，读者看到标题和链接时就知道它们属于模拟样例。
        System.out.println("Research Radar V0.0.1 | 模拟数据");
        System.out.println(formatDataset(dataset));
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
