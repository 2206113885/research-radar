/* 历史展示模块：将已提交结果或列表读取到的同一版历史转换为中文报告。 */
package researchradar;

import java.io.PrintStream;
import java.util.LinkedHashMap;
import java.util.List;
import researchradar.CandidateGroups.Identity;
import researchradar.CandidateGroups.Local;

/** 报告只读取不可变历史对象，提交失败时不会产生新增清单。 */
final class CandidateHistoryReport {
    /** 格式化方法没有共享状态。 */
    private CandidateHistoryReport() {}

    /** @param key 已核验的自身 DOI 或缺 DOI 身份
     * @return 可直接查回原始平台记录的展示名称 */
    private static String name(Identity key) {
        if (key instanceof CandidateGroups.Doi doi) return doi.name();
        Local local = (Local) key;
        return local.channel().label + "[" + local.id() + "]";
    }

    /** @param result 本次发布的比较结果
     * @param out 输出新增和变动的明细；重复项只计数 */
    static void saved(HistoryComparison result, PrintStream out) {
        int added = 0, duplicates = 0, changed = 0;
        for (var change : result.changes()) {
            if (change.added()) {
                added++;
                out.println("首次发现身份 " + name(change.group().identity()));
                for (var member : change.group().rows()) {
                    var row = member.row();
                    out.printf("  %s[%s] %s | 命中 %s%n", row.channel().label, row.recordId(),
                            String.join(" / ", row.titles()), member.reasons().isEmpty() ? "无" : member.reasons());
                }
            } else if (change.unchanged()) {
                duplicates++;
            } else {
                changed++;
                for (var local : change.newSources()) out.println("新增来源证据 " + name(change.group().identity()) + " ← " + name(local));
                for (var local : change.updates()) out.println("元数据变化 " + name(change.group().identity()) + " ← " + name(local));
            }
        }
        out.printf("历史提交成功：新增 %d，历史重复 %d，证据变化 %d，候选总数 %d%n",
                added, duplicates, changed, result.history().candidates().size());
        conflicts(result.history(), out);
    }

    /** @param history 已校验的历史
     * @param out 报告持续保留的来源身份矛盾 */
    private static void conflicts(CandidateHistory history, PrintStream out) {
        for (var claim : history.claims()) {
            if (claim.identities().size() > 1) out.printf("历史身份冲突：%s 对应 %s%n", name(claim.local()),
                    claim.identities().stream().map(k -> k instanceof Local ? "缺 DOI" : name(k)).toList());
        }
    }

    /** 展示每个组的观察时期，编号可在同一来源的快照表中查到对应元数据。
     * @param history 从 JSON 恢复的快照
     * @param out 只读列表输出 */
    static void list(CandidateHistory history, PrintStream out) {
        for (var entry : history.candidates()) {
            out.printf("候选 %s | 首次发现 %s | 最近发现 %s%n", name(entry.identity()), entry.firstSeen(), entry.lastSeen());
            for (var source : entry.sources()) {
                out.println("  来源 " + name(source.local()));
                int index = 0;
                for (var row : source.snapshots()) {
                    out.printf("    快照 %d：%s | 自身 DOI [%s] | 描述 %s | 出版 %s | %s %s%n",
                            index++, row.titles(), row.doi(), row.descriptions(), row.publication(),
                            row.channel().createdEvent, row.created());
                    out.printf("      仓储 [%s] | 链接 [%s] | 概念 [%s] | 版本 [%s] | 序号 [%s] | 关系 %s%n",
                            row.repository(), row.landingPage(), row.conceptDoi(), row.version(), row.versionIndex(), row.relations());
                }
                for (var period : source.periods()) out.printf("    %s 至 %s：观察到快照 %s%n",
                        period.firstSeen(), period.lastSeen(), period.snapshots());
            }
        }
        conflicts(history, out);
        var claims = new LinkedHashMap<List<String>, List<Identity>>();
        for (var claim : history.claims()) claims.put(List.of(claim.local().channel().label, claim.local().id()), claim.identities());
        for (var old : history.legacy()) {
            var keys = claims.get(List.of(old.source(), old.id()));
            String association = keys == null ? "待核对" : keys.size() == 1 ? name(keys.getFirst()) : "身份冲突，无法唯一关联";
            out.printf("旧记录 %s[%s] | %s | %s | %s | %s | 原 DOI、平台创建、首次及最近发现时间未知 | 关联 %s%n",
                    old.source(), old.id(), old.title(), old.description(), old.publicationDate(), old.link(), association);
        }
        out.printf("候选总数 %d，旧记录 %d%n", history.candidates().size(), history.legacy().size());
    }
}
