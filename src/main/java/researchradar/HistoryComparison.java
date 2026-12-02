/* 跨轮比较模块：在文件锁内用本轮推荐组扩充旧快照，生成与这次提交对应的业务结果。 */
package researchradar;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import researchradar.CandidateGroups.Group;
import researchradar.CandidateGroups.Identity;
import researchradar.CandidateGroups.Local;
import researchradar.CandidateHistory.*;

/** 一次比较的不可变返回值。
 * @param history 完整的新状态
 * @param changes 按本轮推荐组顺序排列的变化明细 */
record HistoryComparison(CandidateHistory history, List<Change> changes) {
    /** 每个推荐组或本次取得的已跟踪组一项；同组可同时观察到新增来源和旧来源变化。
     * @param group 本次提交的推荐组，提供身份键和报告所需的逐条命中依据
     * @param added 该身份在新版候选历史中首次出现
     * @param newSources 首次出现在既有组内的平台身份
     * @param updates 此前已建档且这次元数据变化的平台身份 */
    record Change(Group group, boolean added, List<Local> newSources, List<Local> updates) {
        /** 明细在原子移动成功后交给报告。 */
        Change { newSources = List.copyOf(newSources); updates = List.copyOf(updates); }

        /** @return 本轮只确认已有元数据的身份 */
        boolean unchanged() { return !added && newSources.isEmpty() && updates.isEmpty(); }
    }

    /** 固定顺序，避免打印结果时读到其他进程下一次提交的统计。 */
    HistoryComparison { changes = List.copyOf(changes); }

    /** 本轮提交按身份计数，同组有多种证据变化也只计一个变化组。
     * @param added 首次推荐
     * @param duplicates 推荐且仅确认原证据
     * @param changed 推荐且证据变化
     * @param trackedConfirmed 未命中，仅确认原证据
     * @param trackedChanged 未命中，证据变化
     * @param total 提交时历史中的全部候选身份 */
    record Counts(int added, int duplicates, int changed, int trackedConfirmed, int trackedChanged, int total) {}

    /** @return 从锁内比较明细汇总的两套互斥计数，供控制台、日志与简报共用 */
    Counts counts() {
        int added = 0, duplicates = 0, changed = 0, confirmed = 0, trackedChanged = 0;
        for (var change : changes) {
            if (!change.group().recommended()) {
                if (change.unchanged()) confirmed++;
                else trackedChanged++;
            } else if (change.added()) added++;
            else if (change.unchanged()) duplicates++;
            else changed++;
        }
        return new Counts(added, duplicates, changed, confirmed, trackedChanged, history.candidates().size());
    }

    /** @param old 持锁加载的上一版
     * @param scan 双源成功后的同一份预览结果
     * @param now 实际运行时钟，与窗口覆盖值独立
     * @return 尚待原子提交的历史及明细 */
    static HistoryComparison compare(CandidateHistory old, CandidateGroups.Result scan, Instant now) {
        var entries = new LinkedHashMap<Identity, Entry>();
        old.candidates().forEach(e -> entries.put(e.identity(), e));
        var claims = new LinkedHashMap<Local, LinkedHashSet<Identity>>();
        old.claims().forEach(c -> claims.put(c.local(), new LinkedHashSet<>(c.identities())));
        var changes = new ArrayList<Change>();
        for (var group : scan.groups()) {
            var previous = entries.get(group.identity());
            // 首次收录需要命中。已收录身份只要实际返回，就可确认观察或补充证据。
            if (previous == null && !group.recommended()) continue;
            var sources = new LinkedHashMap<Local, Evidence>();
            if (previous != null) previous.sources().forEach(s -> sources.put(s.local(), s));
            var added = new ArrayList<Local>();
            var updates = new ArrayList<Local>();
            for (var item : bySource(group).entrySet()) {
                Local local = item.getKey();
                var before = sources.get(local);
                var after = observe(local, before, item.getValue(), now);
                if (before == null && previous != null) added.add(local);
                if (before != null && before.periods().size() != after.periods().size()) updates.add(local);
                sources.put(local, after);
                claims.computeIfAbsent(local, unused -> new LinkedHashSet<>());
            }
            entries.put(group.identity(), new Entry(group.identity(), List.copyOf(sources.values())));
            changes.add(new Change(group, previous == null, added, updates));
        }
        // 独立保存同轮检测到的冲突声明；即使两侧都未推荐，也不创建候选或元数据快照。
        for (var conflict : scan.conflicts()) claims.computeIfAbsent(conflict.local(), unused -> new LinkedHashSet<>());
        var migratedIds = new java.util.HashSet<List<String>>();
        for (var legacy : old.legacy()) migratedIds.add(List.of(legacy.source(), legacy.id()));
        // 已跟踪 ID 即使本次另一个声称的 DOI 没命中也要标出冲突，仅保存这条身份声明。
        for (var group : scan.groups()) {
            for (var member : group.rows()) {
                var row = member.row();
                var local = new Local(row.channel(), row.recordId());
                if (migratedIds.contains(List.of(local.channel().label, local.id()))) {
                    claims.computeIfAbsent(local, unused -> new LinkedHashSet<>());
                }
                var keys = claims.get(local);
                if (keys != null) keys.add(group.identity());
            }
        }
        var known = claims.entrySet().stream().map(e -> new Claim(e.getKey(), List.copyOf(e.getValue()))).toList();
        return new HistoryComparison(new CandidateHistory(2, List.copyOf(entries.values()), known, old.legacy()), changes);
    }

    /** @param group 本次需要比较的身份组
     * @return 保留未命中成员，按来源联合身份组织待比较的元数据 */
    private static Map<Local, List<DatasetCandidate>> bySource(Group group) {
        var rows = new LinkedHashMap<Local, List<DatasetCandidate>>();
        for (var member : group.rows()) {
            var row = member.row();
            rows.computeIfAbsent(new Local(row.channel(), row.recordId()), unused -> new ArrayList<>()).add(row);
        }
        return rows;
    }

    /** 比较本次见到的不同快照集合，重复页、关键词及页内顺序均不构成元数据变更。
     * @param local 来源身份
     * @param before 旧证据，首次出现时为 null
     * @param rows 当前同来源的全部成员
     * @param now 本次采集的实际观测时刻
     * @return 含最新确认时间和可回溯状态的来源证据 */
    private static Evidence observe(Local local, Evidence before, List<DatasetCandidate> rows, Instant now) {
        var snapshots = before == null ? new ArrayList<DatasetCandidate>() : new ArrayList<>(before.snapshots());
        var periods = before == null ? new ArrayList<Period>() : new ArrayList<>(before.periods());
        var indices = new java.util.TreeSet<Integer>();
        for (var row : rows) {
            int i = 0;
            // URI.equals 会忽略主机大小写和转义拼写；元数据快照还需保留链接原文。
            while (i < snapshots.size() && !(row.equals(snapshots.get(i)) &&
                    Objects.equals(Objects.toString(row.landingPage(), null),
                            Objects.toString(snapshots.get(i).landingPage(), null)))) i++;
            if (i == snapshots.size()) snapshots.add(row);
            indices.add(i);
        }
        var current = List.copyOf(indices);
        Instant start = now;
        if (!periods.isEmpty()) {
            var last = periods.getLast();
            if (now.isBefore(last.lastSeen())) throw new IllegalArgumentException("运行时钟早于该来源的最近发现");
            if (last.snapshots().equals(current)) start = periods.removeLast().firstSeen();
        }
        periods.add(new Period(start, now, current));
        return new Evidence(local, snapshots, periods);
    }
}
