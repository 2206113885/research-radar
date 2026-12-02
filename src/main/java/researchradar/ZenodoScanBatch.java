/*
 * 扫描采集模块：按页调用 ZenodoClient，用 ZenodoDatasetParser 累积候选和分页证据。
 * ZenodoScanCommand 只能在 collect 正常返回后取得整批记录并交给筛选器和存储。
 */
package researchradar;

import java.io.IOException;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.Set;
import researchradar.model.Dataset;

/** 表示同一固定时间窗口的一次分页采集。对象只在内存中工作，失败时尚未接触历史文件。 */
final class ZenodoScanBatch {
    /** 每次扫描最多发起十次页查询，每页最多 25 条，探测空末页同样占用一次预算。 */
    static final int MAX_PAGES = 10;

    /** 继续、自然结束和预算耗尽有不同的证据，报告需要区分最后一页恰好用尽预算的情况。 */
    private enum End {
        CONTINUE("继续请求"), EMPTY("空页，分页结束"), SHORT("不足一页且无后续信号"),
        TOTAL("已达到平台报告总数且无下一页链接"),
        LIMIT_MORE("有限覆盖，已用完页数预算，平台仍指示有候选"),
        LIMIT_UNKNOWN("有限覆盖，已用完页数预算，仍需探测下一页");

        /** 输出给读者的结束原因。 */
        private final String description;

        /** 保存此种分页决策的含义。
         * @param description 对应的中文说明 */
        End(String description) {
            this.description = description;
        }
    }

    /** 页内和页间均按取得顺序追加，跨页重复仍会进入原有筛选和存储流程。 */
    private final List<Dataset> datasets = new ArrayList<>();
    /** 每条跳过原因带有页号和页内序号。 */
    private final List<String> skipped = new ArrayList<>();
    /** 每次成功查询的 HTTP 状态和原始条数，列表长度就是成功扫描的请求页数。 */
    private final List<String> pageSummaries = new ArrayList<>();
    /** 所有已见非空页的成员，用来识别相邻或隔页重放。 */
    private final Set<ZenodoDatasetParser.PageMembers> seenPages = new HashSet<>();
    /** 包含筛选前所有能辨认的 Zenodo ID，只用于候选覆盖统计。 */
    private final Set<String> candidateIds = new HashSet<>();
    /** 已观察到的不同精确总数，按出现顺序保留，发生变化时可以如实报告。 */
    private final LinkedHashSet<Long> exactTotals = new LinkedHashSet<>();
    /** 平台以 gte 表达的最大下界，缺省时为零。 */
    private long lowerBound;
    /** ID 无法辨认的原始记录次数，这些元素使覆盖比例的分子存在不确定性。 */
    private int unidentified;
    /** 只有自然到末页或达到预算时才能完成采集。 */
    private End end = End.CONTINUE;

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
    static ZenodoScanBatch collect(ZenodoClient client, ZenodoScanWindow window, List<String> keywords)
            throws IOException {
        var batch = new ZenodoScanBatch();
        var parser = new ZenodoDatasetParser();
        String query = ZenodoClient.recentQuery(keywords, window);
        for (int number = 1; number <= MAX_PAGES && batch.end == End.CONTINUE; number++) {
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
        if (page.nextPage().isPresent() && page.nextPage().getAsInt() != number + 1) {
            throw new IOException("links.next 指向第 " + page.nextPage().getAsInt() + " 页，预期第 " + (number + 1) + " 页");
        }
        int count = page.rawCount();
        if (count > 0 && !seenPages.add(page.members())) {
            throw new IOException("重复页面，全部候选与先前一页相同");
        }

        // addAll 保留本页的原始次序。另一个 Set 只用来测量覆盖，绝不从业务列表中删除重复项。
        datasets.addAll(page.datasets());
        for (String reason : page.skipped()) {
            skipped.add("第 " + number + " 页" + reason);
        }
        pageSummaries.add("第 " + number + " 页：HTTP " + status + "，" + count + " 条");
        candidateIds.addAll(page.members().ids());
        unidentified += page.members().unidentified().size();
        if (page.total().exact()) {
            exactTotals.add(page.total().value());
        } else {
            lowerBound = Math.max(lowerBound, page.total().value());
        }

        // 优先读本页给出的计数。如果本页没有精确值，仍可参考先前一致的总数或已知下界。
        OptionalLong exact = comparableTotal();
        long indicated = page.total().exact() ? page.total().value() : exact.orElse(lowerBound);
        boolean more = page.nextPage().isPresent() || indicated > rawCount();
        boolean probe = count == ZenodoClient.SCAN_PAGE_SIZE && !page.total().exact() && exact.isEmpty();
        if (count == 0 && more) {
            throw new IOException("空页与下一页链接或尚未取足的总数矛盾");
        }
        if (more || probe) {
            // 在第十页仍看到下一页，与第十页恰好是末页有不同的报告含义。
            if (number == MAX_PAGES) {
                end = more ? End.LIMIT_MORE : End.LIMIT_UNKNOWN;
            }
        } else if (count == 0) {
            end = End.EMPTY;
        } else if (count < ZenodoClient.SCAN_PAGE_SIZE) {
            end = End.SHORT;
        } else {
            end = End.TOTAL;
        }
    }

    /** @return 送往已有筛选器的只读快照，保留跨页顺序和重复项 */
    List<Dataset> datasets() {
        return List.copyOf(datasets);
    }

    /** @return 所有已解析数组的长度之和，包括被跳过的记录和重复出现的 ID */
    private int rawCount() {
        return datasets.size() + skipped.size();
    }

    /** @return 与各页已知下界和已见不同 ID 数都相容的唯一精确分母，无法核实时为空 */
    private OptionalLong comparableTotal() {
        if (exactTotals.size() == 1) {
            long total = exactTotals.getFirst();
            if (total >= lowerBound && total >= candidateIds.size()) {
                return OptionalLong.of(total);
            }
        }
        return OptionalLong.empty();
    }

    /** 在安全保存成功之后列出平台分页证据和逐条映射统计。
     * @param out 本次命令的成功输出流 */
    void printSummary(PrintStream out) {
        OptionalLong exact = comparableTotal();
        String totalText = "未知";
        if (exact.isPresent()) {
            totalText = Long.toString(exact.getAsLong());
        } else if (!exactTotals.isEmpty()) {
            totalText = "无法核实（各页精确值 " + exactTotals + " 与本次观测无法确定统一分母）";
        } else if (lowerBound > 0) {
            totalText = "至少 " + lowerBound + "（下界）";
        }
        out.println("平台报告的候选总数：" + totalText);
        out.println("实际请求页数：" + pageSummaries.size());
        pageSummaries.forEach(out::println);
        out.println("实际获取记录数：" + rawCount());
        out.println("可辨认的不同候选 ID 数：" + candidateIds.size());
        out.println("是否达到页数上限：" + (pageSummaries.size() == MAX_PAGES ? "是" : "否"));
        out.println("是否存在尚未获取的候选记录：" + remaining(exact));
        boolean limited = end == End.LIMIT_MORE || end == End.LIMIT_UNKNOWN;
        out.println("分页状态：" + (limited ? "有限覆盖（请求预算截断）" : "完整分页（按返回信号自然结束）"));
        out.println("分页结束原因：" + end.description);
        out.println("平台候选覆盖比例：" + coverage(exact));
        out.println("覆盖比例基于逐页观测，索引可能变化。领域数据集召回率需要独立的相关数据集全集。");
        out.println("有效数据集数：" + datasets.size());
        // 字段完整性的分母是进入筛选的每一次有效输入，跨页重现也按出现次数计入。
        out.println("有效数据集中缺少描述的记录数：" + datasets.stream().filter(dataset -> !dataset.hasDescription()).count());
        out.println("跳过数量：" + skipped.size());
        skipped.forEach(reason -> out.println("  " + reason));
    }

    /** @param exact 可比较的精确平台分母
     * @return 根据分页指示或不同 ID 数推断的剩余情况，证据不足时明确返回未知 */
    private String remaining(OptionalLong exact) {
        if (end == End.LIMIT_MORE) {
            return "是（平台仍有后续信号）";
        }
        if (exact.isPresent()) {
            long gap = exact.getAsLong() - candidateIds.size();
            if (gap == 0) {
                return "否（按本次平台响应）";
            }
            if (gap > unidentified) {
                return "是（按平台总数与已见候选比较）";
            }
        }
        return "未知（现有分页证据不足）";
    }

    /** @param exact 可比较的精确平台分母
     * @return 不同候选 ID 所占比例；分母为零、不可核实或缺少身份时保留原因 */
    private String coverage(OptionalLong exact) {
        if (exact.isEmpty() || unidentified > 0) {
            return "无法核实（缺少统一精确总数或候选 ID）";
        }
        long total = exact.getAsLong();
        if (total == 0) {
            return "不适用（平台候选为 0）";
        }
        return String.format(Locale.ROOT, "%d/%d（%.1f%%）", candidateIds.size(), total,
                100.0 * candidateIds.size() / total);
    }
}
