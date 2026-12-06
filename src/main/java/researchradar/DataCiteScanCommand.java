/*
 * 只读预览命令：Main 提供客户端和词表路径，命令读一页、解释元数据，并输出本地匹配结果。
 */
package researchradar;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;

/** 协调 DataCite 的首页预览。依赖只有网络客户端、词表与输出流，生命周期中没有历史存储。 */
final class DataCiteScanCommand {
    /** 只提供首页请求的 DataCite 连接。 */
    private final DataCiteClient client;
    /** 启动目录中的可选覆盖词表，加载规则与 Zenodo 一致。 */
    private final Path keywordFile;

    /** 固定本次命令的外部输入位置。
     * @param client 生产端点或本地测试端点
     * @param keywordFile 优先读取的配置路径 */
    DataCiteScanCommand(DataCiteClient client, Path keywordFile) {
        this.client = client;
        this.keywordFile = keywordFile;
    }

    /** 成功后输出所有有效候选，包括没有标题或描述子串命中的平台候选。
     * @param window 入口从系统时钟读取一次后建立的窗口
     * @param out 接收成功预览的输出流
     * @param err 接收配置、网络或整页诊断的输出流
     * @return 成功为 0，失败为 1 */
    int run(ScanWindow window, PrintStream out, PrintStream err) {
        try {
            KeywordConfig config = KeywordConfig.load(keywordFile);
            List<String> keywords = config.filter().keywords();
            var response = client.fetchFirstPage(keywords, window);
            var page = new DataCiteResponseParser().parse(response.body(), window);
            out.println("Research Radar V0.4.10.2 | DataCite 只读预览 | HTTP " + response.statusCode());
            out.println("DOI 记录创建时间（UTC，含两端）：" + window.start() + " 至 " + window.end());
            out.println("关键词配置来源：" + config.source());
            out.println("启用关键词（" + keywords.size() + " 个）：" + String.join("、", keywords));
            out.println("范围：仅第一页，最多 " + DataCiteClient.PAGE_SIZE + " 条，按 DataCite created 降序");
            out.println("平台候选总数（meta.total）：" + page.total());
            List<DataCiteRecord> records = page.records();
            out.println("本页实际取得：" + (records.size() + page.skipped().size()));
            out.println("本页有效 Dataset：" + records.size());
            out.println("本页跳过：" + page.skipped().size());
            page.skipped().forEach(out::println);
            out.println("下一页链接（links.next）：" + (page.hasNext() ? "已提供，本次未请求" : "未提供"));

            // 每条有效候选都展示。原因只在这一条的独立标题、描述内计算一次，可命中多个词。
            int matched = 0;
            for (DataCiteRecord record : records) {
                List<String> reasons = config.filter().matchingKeywords(record.titles(), record.descriptions());
                if (!reasons.isEmpty()) {
                    matched++;
                }
                printRecord(out, record, reasons);
            }
            out.println();
            out.println("本页关键词命中记录数：" + matched);
            out.println("本页有效但未命中：" + (records.size() - matched));
            out.println("本页有效记录中可能属于 Zenodo：" + records.stream().filter(DataCiteRecord::possiblyZenodo).count());
            out.println("本页有效记录的字段缺失条数（分母 " + records.size() + "）");
            out.println("  缺描述：" + records.stream().filter(r -> r.descriptions().isEmpty()).count());
            out.println("  缺出版日期或年份：" + records.stream().filter(r -> r.publication() == null).count());
            out.println("  缺仓储账户：" + records.stream().filter(r -> r.repositoryId().isEmpty()).count());
            out.println("  缺页面链接：" + records.stream().filter(r -> r.landingPage() == null).count());
            return 0;
        } catch (IOException failure) {
            err.println("DataCite 预览失败（UTC " + window.start() + " 至 " + window.end() + "）：" + failure.getMessage());
            return 1;
        }
    }

    /** 按原顺序逐项显示多值字段，只有显示层生成缺失提示，避免提示文字参与筛选。
     * @param out 预览输出流
     * @param record 一个有效 DOI 资源
     * @param reasons 该资源的全部本地命中词，按配置顺序排列 */
    private static void printRecord(PrintStream out, DataCiteRecord record, List<String> reasons) {
        out.println();
        out.println("DOI：" + record.doi());
        record.titles().forEach(title -> out.println("标题：" + title));
        if (record.descriptions().isEmpty()) {
            out.println("描述：未提供");
        } else {
            record.descriptions().forEach(description -> out.println("描述：" + description));
        }
        var publication = record.publication();
        out.println("出版日期或年份：" + (publication == null ? "未提供" : publication.value() + "（" + publication.field() + "）"));
        out.println("DataCite 创建时间（UTC）：" + record.created());
        out.println("仓储账户：" + (record.repositoryId().isEmpty() ? "未提供" : record.repositoryId()));
        out.println("页面链接：" + (record.landingPage() == null ? "未提供" : record.landingPage()));
        out.println("命中关键词：" + (reasons.isEmpty() ? "无" : String.join("、", reasons)));
    }
}
