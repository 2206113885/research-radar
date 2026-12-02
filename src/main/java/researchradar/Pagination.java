/* 分页模块：保存命令与多源预览共享页预算、重放检测、总数核验和结束规则。 */
package researchradar;

import java.io.IOException;
import java.io.PrintStream;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;

/** 每个查询独占一个状态对象。它只积累分页证据，业务记录的归属由调用方管理。 */
final class Pagination {
    /** 该来源的逻辑页预算，探测空末页也占一页。 */
    private final int maxPages;
    /** 页内给出的 next 与已见身份数已达到精确总数的证据同时出现。 */
    private boolean conflictingNext;

    /** @param maxPages 当前来源可请求的最多页数 */
    Pagination(int maxPages) {
        if (maxPages < 1) {
            throw new IllegalArgumentException("页数预算须为正整数");
        }
        this.maxPages = maxPages;
    }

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

    /** 所有已见非空页的成员，用来识别相邻或隔页重放。 */
    private final Set<PageMembers> seenPages = new HashSet<>();
    /** 包含筛选前所有能辨认的平台 ID，只用于候选覆盖统计。 */
    private final Set<String> candidateIds = new HashSet<>();
    /** 已观察到的不同精确总数，按出现顺序保留，发生变化时可以如实报告。 */
    private final LinkedHashSet<Long> exactTotals = new LinkedHashSet<>();
    /** 平台以 gte 表达的最大下界，缺省时为零。 */
    private long lowerBound;
    /** ID 无法辨认的原始记录次数，这些元素使覆盖比例的分子存在不确定性。 */
    private int unidentified;
    /** 只有自然到末页或达到预算时才能完成采集。 */
    private End end = End.CONTINUE;

    /** 成功通过页号与重放核验的原始记录次数。 */
    private int received;

    /** @return 当前是否还有预算且需要下一次请求 */
    boolean needsPage() {
        return end == End.CONTINUE;
    }

    /** @param number 本次请求的本地编号
     * @param capacity 平台查询的页容量
     * @param count 原始数组长度
     * @param total 当前响应的计数
     * @param isExact 当前计数是否精确
     * @param next 适配器从链接取出的唯一页号
     * @param members 原始数组内的身份与不可辨认行
     * @throws IOException 页号、整页成员或结束证据矛盾；调用方须弃用本批 */
    void accept(int number, int capacity, int count, long total, boolean isExact,
                OptionalInt next, PageMembers members) throws IOException {
        if (next.isPresent() && next.getAsInt() != number + 1) {
            throw new IOException("links.next 指向第 " + next.getAsInt() + " 页，预期第 " + (number + 1) + " 页");
        }
        if (count > 0 && !seenPages.add(members)) {
            throw new IOException("重复页面，全部候选与先前一页相同");
        }

        received += count;
        candidateIds.addAll(members.ids());
        unidentified += members.unidentified().size();
        if (isExact) {
            exactTotals.add(total);
        } else {
            lowerBound = Math.max(lowerBound, total);
        }

        // 优先读本页给出的计数。如果本页没有精确值，仍可参考先前一致的总数或已知下界。
        OptionalLong exact = comparableTotal();
        long indicated = isExact ? total : exact.orElse(lowerBound);
        // 即使后来探测到空页，也保留这次矛盾；不能据此声明已核实完整覆盖。
        long reportedExact = isExact ? total : exact.orElse(-1);
        if (next.isPresent() && reportedExact == candidateIds.size()) {
            conflictingNext = true;
        }
        boolean more = next.isPresent() || indicated > received;
        boolean probe = count == capacity && !isExact && exact.isEmpty();
        if (count == 0 && more) {
            throw new IOException("空页与下一页链接或尚未取足的总数矛盾");
        }
        if (more || probe) {
            // 在预算末页仍看到下一页，与恰好在该页自然结束有不同的报告含义。
            if (number == maxPages) {
                end = more ? End.LIMIT_MORE : End.LIMIT_UNKNOWN;
            }
        } else if (count == 0) {
            end = End.EMPTY;
        } else if (count < capacity) {
            end = End.SHORT;
        } else {
            end = End.TOTAL;
        }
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

    /** @return 已经观察到的链接与计数冲突；后页失败也须保留这份证据 */
    boolean hasConflictingNext() {
        return conflictingNext;
    }

    /** @return 各页能支持的平台总数或不确定性的依据 */
    String totalText() {
        OptionalLong exact = comparableTotal();
        String totalText = "未知";
        if (exact.isPresent()) {
            totalText = Long.toString(exact.getAsLong());
        } else if (!exactTotals.isEmpty()) {
            totalText = "无法核实（各页精确值 " + exactTotals + " 与本次观测无法确定统一分母）";
        } else if (lowerBound > 0) {
            totalText = "至少 " + lowerBound + "（下界）";
        }
        return totalText;
    }

    /** 已核验页面的覆盖依据。未完成的来源仅能提供观测，不能确认完整批次。
     * @param status 自然结束、有限覆盖或未完成
     * @param reason 分页停止依据
     * @param distinctIds 已见不同 ID 数
     * @param platformTotal 平台分母的可比性
     * @param ratio 有效比例或无法核实的原因 */
    record Coverage(String status, String reason, int distinctIds, String platformTotal, String ratio) {}

    /** @return 本次分页决策快照，供运行记录和简报直接取用 */
    Coverage snapshot() {
        return new Coverage(status(), end.description, candidateIds.size(), totalText(), coverage(comparableTotal()));
    }

    /** @return 基于已观察到的分页证据给出的覆盖状态 */
    private String status() {
        if (needsPage()) return "批次未完成";
        var exact = comparableTotal();
        boolean limited = end == End.LIMIT_MORE || end == End.LIMIT_UNKNOWN;
        String status = "完整分页（按返回信号自然结束）";
        if (limited) {
            status = "有限覆盖（请求预算截断）";
        } else if (conflictingNext || exact.isEmpty() || unidentified > 0) {
            status = "自然分页结束，候选覆盖无法核实";
        } else if (candidateIds.size() < exact.getAsLong()) {
            status = "自然分页结束，已见不同 ID 少于平台总数";
        }
        return status;
    }

    /** @param out 自然结束或达到预算后输出的分页证据
     * @param pages 实际取得的页数 */
    void printCoverage(PrintStream out, int pages) {
        OptionalLong exact = comparableTotal();
        out.println("可辨认的不同候选 ID 数：" + candidateIds.size());
        out.println("是否达到页数上限：" + (pages == maxPages ? "是" : "否"));
        out.println("是否存在尚未获取的候选记录：" + remaining(exact));
        out.println("分页状态：" + status());
        out.println("分页结束原因：" + end.description);
        out.println("平台候选覆盖比例：" + coverage(exact));
        out.println("覆盖比例基于逐页观测，索引可能变化。领域数据集召回率需要独立的相关数据集全集。");
    }

    /** @param exact 可比较的精确平台分母
     * @return 根据分页指示或不同 ID 数推断的剩余情况，证据不足时明确返回未知 */
    private String remaining(OptionalLong exact) {
        if (conflictingNext) {
            return "未知（分页证据冲突）";
        }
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
        if (conflictingNext) {
            return "无法核实（分页证据冲突：不同 ID 数已达精确总数，仍有 next）";
        }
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
