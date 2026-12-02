/* 历史领域模型：Jackson 与存储命令共用这些不可变值，读取文件时同样检查引用及身份。 */
package researchradar;

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import researchradar.CandidateGroups.Identity;
import researchradar.CandidateGroups.Local;
import researchradar.store.DatasetStore.StoredRecord;

/** 完整的第二版历史。列表保留首次顺序，来源声明也保留与已跟踪平台 ID 冲突的未推荐身份。
 * @param schemaVersion 当前文件格式号
 * @param candidates 已推荐的身份组
 * @param claims 已跟踪平台 ID 的不同身份声明
 * @param legacy 原六字段证据，不具备平台创建事件 */
record CandidateHistory(int schemaVersion, List<Entry> candidates, List<Claim> claims, List<StoredRecord> legacy) {
    /** 每个来源将不同元数据只存一次。一个时期记下该次扫描实际见到的快照编号集合。
     * @param firstSeen 该状态首次观测的运行时刻
     * @param lastSeen 最近确认该状态的运行时刻
     * @param snapshots 指向本来源快照表的零基编号，按首次建档的编号排列 */
    record Period(Instant firstSeen, Instant lastSeen, List<Integer> snapshots) {
        /** 检查时间次序与非空引用列表，防止读取时丢失时间或重复解释快照。 */
        Period {
            require(!firstSeen.isAfter(lastSeen), "观察时间倒置");
            snapshots = List.copyOf(snapshots);
            require(!snapshots.isEmpty() && snapshots.equals(snapshots.stream().distinct().sorted().toList()),
                    "快照编号应非空、有序且唯一");
        }
    }

    /** 一个渠道及内部 ID 的快照字典和历次状态。回到旧状态时只需再次引用其编号。 */
    record Evidence(Local local, List<DatasetCandidate> snapshots, List<Period> periods) {
        /** 校验每条候选及时间段属于同一来源，所有快照编号都必须可达。 */
        Evidence {
            snapshots = List.copyOf(snapshots);
            periods = List.copyOf(periods);
            require(!periods.isEmpty(), "缺少观察时期");
            var referenced = new HashSet<Integer>();
            Period previous = null;
            for (var period : periods) {
                if (previous != null) {
                    require(!period.firstSeen().isBefore(previous.lastSeen())
                            && !previous.snapshots().equals(period.snapshots()), "相邻观察时期矛盾");
                }
                referenced.addAll(period.snapshots());
                previous = period;
            }
            require(referenced.size() == snapshots.size(), "快照数量与引用不符");
            for (int i = 0; i < snapshots.size(); i++) {
                var row = snapshots.get(i);
                require(referenced.contains(i) && row.channel() == local.channel() && row.recordId().equals(local.id()),
                        "快照来源或编号不符");
                var publication = row.publication();
                if (publication != null) {
                    require(publication.field() != null && !publication.field().isBlank()
                            && publication.equals(PublicationDate.read(publication.field(), publication.raw())),
                            "出版原文与精度不符");
                }
            }
        }
    }

    /** 身份下允许来自多个渠道或平台 ID 的独立证据。 */
    record Entry(Identity identity, List<Evidence> sources) {
        /** 同一来源只能建一个字典，其中的每条快照都要符合组键。 */
        Entry {
            sources = List.copyOf(sources);
            require(!sources.isEmpty(), "空身份组");
            var locals = new HashSet<Local>();
            for (var evidence : sources) {
                require(locals.add(evidence.local()), "来源重复");
                for (var row : evidence.snapshots()) {
                    require(CandidateGroups.identity(row).equals(identity), "快照归组错误");
                }
            }
        }

        /** @return 所有来源中最早的实际扫描时间 */
        Instant firstSeen() {
            return sources.stream().map(s -> s.periods().getFirst().firstSeen()).min(Instant::compareTo).orElseThrow();
        }

        /** @return 所有来源中最近的实际扫描时间 */
        Instant lastSeen() {
            return sources.stream().map(s -> s.periods().getLast().lastSeen()).max(Instant::compareTo).orElseThrow();
        }
    }

    /** 平台身份明确声称的所有键。多个键表示持续保留的冲突证据。 */
    record Claim(Local local, List<Identity> identities) {
        /** 缺 DOI 的声明必须对应它自己的渠道及原始 ID。 */
        Claim {
            Objects.requireNonNull(local);
            identities = List.copyOf(identities);
            require(!identities.isEmpty() && new HashSet<>(identities).size() == identities.size(), "身份声明为空或重复");
            for (var key : identities) require(!(key instanceof Local) || key.equals(local), "平台身份不符");
        }
    }

    /** 校验整份引用关系；解析成功但有孤立或错配的来源同样视作文件损坏。 */
    CandidateHistory {
        require(schemaVersion == 2, "未知 schemaVersion：" + schemaVersion);
        candidates = List.copyOf(candidates);
        claims = List.copyOf(claims);
        legacy = List.copyOf(legacy);
        var oldIds = new HashSet<List<String>>();
        for (var old : legacy) require(oldIds.add(List.of(old.source(), old.id())), "旧身份重复");
        Map<Local, Claim> known = new LinkedHashMap<>();
        for (var claim : claims) require(known.put(claim.local(), claim) == null, "重复来源声明");
        var keys = new HashSet<Identity>();
        var tracked = new HashSet<Local>();
        for (var entry : candidates) {
            require(keys.add(entry.identity()), "候选组重复");
            for (var evidence : entry.sources()) {
                tracked.add(evidence.local());
                var claim = known.get(evidence.local());
                require(claim != null && claim.identities().contains(entry.identity()), "缺少来源身份声明");
            }
        }
        for (var claim : claims) {
            var local = claim.local();
            require(tracked.contains(local) || oldIds.contains(List.of(local.channel().label, local.id()))
                    || claim.identities().size() > 1, "孤立的来源声明");
        }
    }

    /** @return 仅在路径确实缺失时作为首次扫描的起点 */
    static CandidateHistory empty() { return new CandidateHistory(2, List.of(), List.of(), List.of()); }

    /** @param condition 领域不变量
     * @param message 供文件诊断显示的具体原因 */
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
