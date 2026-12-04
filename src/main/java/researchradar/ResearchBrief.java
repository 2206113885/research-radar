/* 科研简报：把一次锁内比较的身份变化和本轮覆盖证据排成 UTF-8 Markdown。 */
package researchradar;

import java.util.LinkedHashMap;
import java.util.Objects;
import static researchradar.CandidateHistoryReport.name;

/** 无状态格式化器。输入是本轮不可变比较结果。数据库在历史事务内渲染，文件后端在提交后渲染。 */
final class ResearchBrief {
    /** 仅通过静态方法生成文本。 */
    private ResearchBrief() {}

    /** @param run 本轮运行标识、词表与两端的分页诊断
     * @param window 统一查询窗口
     * @param result 本轮状态锁内比较的结果
     * @return 仅展示新增和变化的简报，零新增也有完整摘要 */
    static String render(ScanRun run, ScanWindow window, HistoryComparison result) {
        var c = result.counts();
        var text = new StringBuilder(run.sources.size() == 2
                ? "# Research Radar 每日科研简报\n\n" : "# Research Radar 科研扫描简报\n\n");
        text.append("运行标识 `").append(run.id).append(run.sources.size() == 2
                        ? "`，双源采集成功，历史已提交。\n\n" : "`，单来源采集成功，历史已提交。\n\n")
                .append("UTC 查询窗口　").append(window.start()).append(" 至 ").append(window.end()).append("\n\n")
                .append("启用关键词　").append(plain(String.join("、", run.keywords))).append("\n\n")
                .append("本轮推荐（按身份）　新增 ").append(c.added()).append("，历史重复 ").append(c.duplicates())
                .append("，证据变化 ").append(c.changed()).append("。历史共 ").append(c.total()).append(" 个身份。\n\n")
                .append("已跟踪且本轮未命中　仅确认 ").append(c.trackedConfirmed())
                .append("，证据变化 ").append(c.trackedChanged()).append("。\n\n## 采集覆盖\n\n");
        run.sources.forEach((label, source) -> {
            var coverage = source.coverage();
            text.append("- ").append(label).append("　").append(source.status()).append("，")
                    .append(source.pages()).append(" 页，").append(source.attempts()).append(" 次尝试，")
                    .append(source.retries()).append(" 次重试。").append(coverage.status()).append("，")
                    .append(coverage.reason()).append("。平台候选覆盖 ").append(coverage.ratio()).append("。\n");
        });
        text.append("\n## 新增身份\n\n");
        if (c.added() == 0) text.append("本轮零新增。\n");
        for (var change : result.changes()) {
            if (!change.added()) continue;
            var group = change.group();
            text.append("### ").append(plain(name(group.identity()))).append("\n\n");
            // 同一来源跨页原样重现只列一次；标题或匹配理由不同的观察仍然保留。
            group.rows().stream().distinct().forEach(member -> {
                var row = member.row();
                text.append("- ").append(plain(String.join(" / ", row.titles()))).append(" · ")
                        .append(plain(name(new CandidateGroups.Local(row.channel(), row.recordId()))))
                        .append(" · DOI ").append(row.doi().isEmpty() ? "未提供" : plain(row.doi()))
                        .append(" · 标题或描述命中 ")
                        .append(member.reasons().isEmpty() ? "无" : plain(String.join("、", member.reasons())));
                if (row.landingPage() != null) text.append(" · <").append(row.landingPage().toASCIIString()).append(">");
                else text.append(" · 页面链接未提供");
                text.append("\n");
            });
            text.append("\n");
        }
        text.append("\n## 已有身份的证据变化\n\n");
        if (c.changed() + c.trackedChanged() == 0) return text.append("本轮没有观察到证据变化。\n").toString();
        var entries = new LinkedHashMap<CandidateGroups.Identity, CandidateHistory.Entry>();
        result.history().candidates().forEach(entry -> entries.put(entry.identity(), entry));
        for (var change : result.changes()) {
            if (change.added() || change.unchanged()) continue;
            var key = change.group().identity();
            text.append("### ").append(plain(name(key))).append(change.group().recommended()
                    ? "（本轮推荐）\n\n" : "（本轮仅跟踪）\n\n");
            for (var local : change.newSources())
                text.append("- 新增来源证据　").append(plain(name(local))).append("\n");
            for (var evidence : entries.get(key).sources()) {
                if (!change.updates().contains(evidence.local())) continue;
                text.append("- 元数据变化　").append(plain(name(evidence.local()))).append("：");
                describeUpdate(text, evidence);
                text.append("\n");
            }
            text.append("\n");
        }
        return text.toString();
    }

    /** 比较最近两个时期。常见的单值观察指出哪些字段变化，多快照列出可在列表命令中查回的编号。
     * @param text 接收当前行的输出缓冲区
     * @param evidence 已在本轮进入新时期的来源证据 */
    private static void describeUpdate(StringBuilder text, CandidateHistory.Evidence evidence) {
        var periods = evidence.periods();
        var before = periods.get(periods.size() - 2).snapshots();
        var after = periods.getLast().snapshots();
        if (before.size() != 1 || after.size() != 1) {
            text.append("观察到的快照集合从 ").append(before).append(" 变为 ").append(after);
            return;
        }
        var old = evidence.snapshots().get(before.getFirst());
        var current = evidence.snapshots().get(after.getFirst());
        var fields = new java.util.ArrayList<String>();
        if (!old.titles().equals(current.titles())) fields.add("标题变为 " + plain(String.join(" / ", current.titles())));
        if (!old.descriptions().equals(current.descriptions())) fields.add("描述");
        if (!old.doi().equals(current.doi())) fields.add("DOI 原文");
        if (!Objects.equals(old.publication(), current.publication())) fields.add("出版值");
        if (!old.created().equals(current.created())) fields.add("平台创建时间");
        if (!old.repository().equals(current.repository())) fields.add("仓储");
        if (!Objects.toString(old.landingPage()).equals(Objects.toString(current.landingPage()))) fields.add("页面链接");
        if (!old.conceptDoi().equals(current.conceptDoi())) fields.add("概念 DOI");
        if (!old.version().equals(current.version())) fields.add("版本标签");
        if (!old.versionIndex().equals(current.versionIndex())) fields.add("版本序号");
        if (!old.relations().equals(current.relations())) fields.add("版本关系");
        text.append(String.join("、", fields));
    }

    /** @param value 平台或词表提供的普通文字
     * @return 折叠换行并转义标记，防止标题改变简报结构 */
    private static String plain(String value) {
        return value.replaceAll("\\s+", " ").replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\\", "\\\\").replace("*", "\\*").replace("_", "\\_").replace("`", "\\`")
                .replace("[", "\\[").replace("]", "\\]").replace("~", "\\~");
    }
}
