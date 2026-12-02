/*
 * 扫描采集模块：按页调用 ZenodoClient，用 ZenodoDatasetParser 累积候选和分页证据。
 * ZenodoScanCommand 只能在 collect 正常返回后取得整批记录并交给筛选器和存储。
 */
package researchradar;

import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import researchradar.model.Dataset;

/** 表示同一固定时间窗口的一次分页采集。对象只在内存中工作，失败时尚未接触历史文件。 */
final class ZenodoScanBatch {
    /** 页内和页间均按取得顺序追加，跨页重复仍会进入原有筛选和存储流程。 */
    private final List<Dataset> datasets = new ArrayList<>();
    /** 每条跳过原因带有页号和页内序号。 */
    private final List<String> skipped = new ArrayList<>();
    /** 每次成功查询的 HTTP 状态和原始条数，列表长度就是成功扫描的请求页数。 */
    private final List<String> pageSummaries = new ArrayList<>();
    /** 同一查询只使用一个预算与覆盖统计对象。 */
    private final Pagination pagination = new Pagination(ZenodoClient.MAX_PAGES);

    /** 限制构造入口，让调用方只能获得 collect 完成的批次。 */
    private ZenodoScanBatch() {}

    /**
     * 复用同一查询、窗口和解析器，按本地页号串行 GET。任意页异常整批抛出，并标明失败页号。
     * @param client 绑定了可信 Records 端点的客户端
     * @param window 入口只读取一次时钟后构造的闭区间
     * @param keywords 启动时读出的词表快照，翻页期间无需访问配置文件
     * @return 已到末页或明确标为有限覆盖的批次
     * @throws IOException 任一页的传输、HTTP 状态、文档结构或分页信号有错
     */
    static ZenodoScanBatch collect(ZenodoClient client, ScanWindow window, List<String> keywords)
            throws IOException {
        var batch = new ZenodoScanBatch();
        var parser = new ZenodoDatasetParser();
        String query = KeywordQuery.createdWithin(keywords, window);
        for (int number = 1; batch.pagination.needsPage(); number++) {
            try {
                var response = client.fetchRecent(query, number);
                var page = parser.parse(response.body(), window);
                batch.accept(number, response.statusCode(), page);
            } catch (IOException failure) {
                throw new IOException("第 " + number + " 页：" + failure.getMessage(), failure);
            }
        }
        return batch;
    }

    /**
     * 验证页号和整页身份后累积记录，再根据本页信号判断是否值得花费一次请求。
     * @param number 实际已请求的本地页号
     * @param status 本次请求的真实 HTTP 成功状态
     * @param page 本页解析结果
     * @throws IOException 链接跳页、整页重放、空页与后续信号相冲突
     */
    private void accept(int number, int status, ZenodoDatasetParser.ParsedPage page) throws IOException {
        int count = page.rawCount();
        pagination.accept(number, ZenodoClient.SCAN_PAGE_SIZE, count, page.total().value(),
                page.total().exact(), page.nextPage(), page.members());
        // addAll 保留本页的原始次序。另一个 Set 只用来测量覆盖，绝不从业务列表中删除重复项。
        datasets.addAll(page.datasets());
        for (String reason : page.skipped()) {
            skipped.add("第 " + number + " 页" + reason);
        }
        pageSummaries.add("第 " + number + " 页：HTTP " + status + "，" + count + " 条");
    }

    /** @return 送往已有筛选器的只读快照，保留跨页顺序和重复项 */
    List<Dataset> datasets() {
        return List.copyOf(datasets);
    }

    /** @return 所有已解析数组的长度之和，包括被跳过的记录和重复出现的 ID */
    private int rawCount() {
        return datasets.size() + skipped.size();
    }

    /** 在安全保存成功之后列出平台分页证据和逐条映射统计。
     * @param out 本次命令的成功输出流 */
    void printSummary(PrintStream out) {
        out.println("平台报告的候选总数：" + pagination.totalText());
        out.println("实际请求页数：" + pageSummaries.size());
        pageSummaries.forEach(out::println);
        out.println("实际获取记录数：" + rawCount());
        pagination.printCoverage(out, pageSummaries.size());
        out.println("有效数据集数：" + datasets.size());
        // 字段完整性的分母是进入筛选的每一次有效输入，跨页重现也按出现次数计入。
        out.println("有效数据集中缺少描述的记录数：" + datasets.stream().filter(dataset -> !dataset.hasDescription()).count());
        out.println("跳过数量：" + skipped.size());
        skipped.forEach(reason -> out.println("  " + reason));
    }
}
