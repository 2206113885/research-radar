/* 迁移审计：读取已与数据库核对一致的历史，展示潜在身份归并所需的原始证据。 */
package researchradar;

import java.io.PrintStream;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;

/** 比较键仅供审阅。存储主键仍使用原始渠道与 ID。 */
final class MigrationAudit {
    /** 审计不持有状态。 */
    private MigrationAudit() {}

    /** @param history 事务回读核对成功的源对象
     * @param out 数量、大小写变体、缺 DOI 与多个 DOI 声明的输出流 */
    static void print(CandidateHistory history, PrintStream out) {
        int sources = 0, snapshots = 0, periods = 0, refs = 0, targets = 0;
        for (var group : history.candidates()) {
            sources += group.sources().size();
            for (var evidence : group.sources()) {
                snapshots += evidence.snapshots().size();
                periods += evidence.periods().size();
                for (var period : evidence.periods()) refs += period.snapshots().size();
            }
        }
        // 每份来源证据在 v2 都有原始声明。旧档可能独立存在，也纳入拼写审计。
        var spellings = new LinkedHashMap<String, Set<String>>();
        int localAndDoi = 0, multipleDoi = 0;
        for (var claim : history.claims()) {
            var local = claim.local();
            if (local.channel() == DatasetCandidate.Channel.DATACITE)
                spellings.computeIfAbsent(DoiIdentity.key(local.id()), unused -> new LinkedHashSet<>()).add(local.id());
            targets += claim.identities().size();
            long doiCount = claim.identities().stream().filter(CandidateGroups.Doi.class::isInstance).count();
            if (doiCount > 0 && doiCount < claim.identities().size()) localAndDoi++;
            if (doiCount > 1) multipleDoi++;
            if (claim.identities().size() > 1)
                out.printf("多键声明 %s → %s%n", CandidateHistoryReport.name(local), claim.identities());
        }
        for (var old : history.legacy()) {
            if (old.source().equals(DatasetCandidate.Channel.DATACITE.label))
                spellings.computeIfAbsent(DoiIdentity.key(old.id()), unused -> new LinkedHashSet<>()).add(old.id());
        }
        int variants = 0;
        for (var pair : spellings.entrySet()) {
            if (pair.getValue().size() > 1) variants++;
            if (pair.getValue().size() > 1 || !pair.getValue().contains(pair.getKey()))
                out.printf("DataCite 比较键 [%s]，原始 ID %s%n", pair.getKey(), pair.getValue());
        }
        out.printf("候选 %d，来源 %d，快照 %d，时期 %d，时期引用 %d，声明 %d，声明目标 %d，旧档 %d%n",
                history.candidates().size(), sources, snapshots, periods, refs, history.claims().size(), targets,
                history.legacy().size());
        out.printf("DataCite 比较键 %d，多拼写键 %d；各渠道缺 DOI 与 DOI 并存声明 %d，多个 DOI 声明 %d%n",
                spellings.size(), variants, localAndDoi, multipleDoi);
    }
}
