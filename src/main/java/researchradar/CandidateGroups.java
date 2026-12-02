/* 身份模块：把成功来源的每次发现挂到可复核的身份键上，另行报告来源内部冲突。 */
package researchradar;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 一次命令独占的内存索引。记录只追加，保留来源、字段原文和每条记录的命中理由。 */
final class CandidateGroups {
    /** 两种键使用不同的 record 类型，消除前缀或分隔符拼接造成的歧义。 */
    @com.fasterxml.jackson.annotation.JsonTypeInfo(use = com.fasterxml.jackson.annotation.JsonTypeInfo.Id.NAME,
            property = "kind")
    @com.fasterxml.jackson.annotation.JsonSubTypes({
            @com.fasterxml.jackson.annotation.JsonSubTypes.Type(value = Doi.class, name = "doi"),
            @com.fasterxml.jackson.annotation.JsonSubTypes.Type(value = Local.class, name = "local")})
    sealed interface Identity permits Doi, Local {}

    /** @param name 按 ASCII 规则折叠的自身 DOI */
    record Doi(String name) implements Identity {
        /** 历史键必须已按同一 ASCII 规则规范化。 */
        Doi {
            if (!DoiIdentity.isName(name) || !name.equals(DoiIdentity.key(name)))
                throw new IllegalArgumentException("历史 DOI 键无效");
        }
    }

    /** @param channel 发现渠道
     * @param id 平台内部 ID 原文 */
    record Local(DatasetCandidate.Channel channel, String id) implements Identity {
        /** 保留来源 ID 原文，空白 ID 无法用于历史关联。 */
        Local {
            java.util.Objects.requireNonNull(channel);
            if (id == null || id.isBlank()) throw new IllegalArgumentException("缺少平台记录 ID");
        }
    }

    /** @param row 已通过来源校验的候选
     * @return 同一观察在预览和历史中共用的身份 */
    static Identity identity(DatasetCandidate row) {
        return row.doi().isEmpty() ? new Local(row.channel(), row.recordId()) : new Doi(DoiIdentity.key(row.doi()));
    }

    /** @param row 原始有效候选
     * @param reasons 本条记录匹配到的不同词，保留配置顺序 */
    record Observation(DatasetCandidate row, List<String> reasons) {
        /** 固定本条发现的筛选依据。 */
        Observation {
            reasons = List.copyOf(reasons);
        }
    }

    /** 组和组内成员都按首次见到的顺序输出。 */
    private final Map<Identity, List<Observation>> groups = new LinkedHashMap<>();
    /** 同一来源身份可能先后声称不同自身 DOI，单独保存全部归组结果以便核查。 */
    private final Map<Local, Set<Identity>> claims = new LinkedHashMap<>();

    /** 概念 DOI 指向观察到的不同版本自身 DOI。集合只用于展示关系，不参与身份分组。 */
    private final Map<String, Set<String>> versionsByConcept = new LinkedHashMap<>();

    /** @param observations 通过分页核验的一个来源批次，允许重复发现 */
    void add(List<Observation> observations) {
        for (var observation : observations) {
            var row = observation.row();
            var local = new Local(row.channel(), row.recordId());
            Identity key = identity(row);
            groups.computeIfAbsent(key, unused -> new ArrayList<>()).add(observation);
            claims.computeIfAbsent(local, unused -> new LinkedHashSet<>()).add(key);
            if (key instanceof Doi doi && !row.conceptDoi().isEmpty()) {
                String concept = DoiIdentity.key(row.conceptDoi());
                if (!concept.equals(doi.name())) {
                    versionsByConcept.computeIfAbsent(concept, unused -> new LinkedHashSet<>()).add(doi.name());
                }
            }
        }
    }

    /** 一个身份下的全部观察；成员和命中理由均固定在本轮。
     * @param identity 已比较的身份键
     * @param rows 按发现顺序保存的全部成员 */
    record Group(Identity identity, List<Observation> rows) {
        /** 复制成员以便继续收集其他批次时仍能读取本快照。 */
        Group { rows = List.copyOf(rows); }

        /** @return 是否至少有一次发现命中本轮词表 */
        boolean recommended() { return rows.stream().anyMatch(o -> !o.reasons().isEmpty()); }
    }

    /** 一个来源身份声称的多个互不相同的键。
     * @param local 原始平台身份
     * @param keys 包含缺 DOI 情况的观察顺序 */
    record Conflict(Local local, List<Identity> keys) {
        /** 固定冲突的两端或多端。 */
        Conflict { keys = List.copyOf(keys); }
    }

    /** 同一概念下的已观察版本，只用于报告关系。 */
    record Family(String concept, List<String> versions) {
        /** 复制平台给出的各版本身份。 */
        Family { versions = List.copyOf(versions); }
    }

    /** 统计的单位依次为身份组、身份组、身份组、发现条数、匹配词次数。 */
    record Stats(int doiGroups, int cross, int recommended, int hitRows, int termHits) {}

    /** 领域结果同时交给展示和存储；所有集合都提供只读快照。 */
    record Result(List<Group> groups, List<Conflict> conflicts, List<Family> families, Stats stats) {
        /** 固定三份有序清单，统计记录本身不可变。 */
        Result {
            groups = List.copyOf(groups);
            conflicts = List.copyOf(conflicts);
            families = List.copyOf(families);
        }
    }

    /** @return 已交付批次的分组快照，包括未命中的成员和可复核计数 */
    Result result() {
        var items = groups.entrySet().stream().map(e -> new Group(e.getKey(), e.getValue())).toList();
        var conflicts = claims.entrySet().stream().filter(e -> e.getValue().size() > 1)
                .map(e -> new Conflict(e.getKey(), List.copyOf(e.getValue()))).toList();
        var families = versionsByConcept.entrySet().stream().filter(e -> e.getValue().size() > 1)
                .map(e -> new Family(e.getKey(), List.copyOf(e.getValue()))).toList();
        int doiGroups = 0, cross = 0, recommended = 0, hitRows = 0, termHits = 0;
        for (var group : items) {
            if (group.identity() instanceof Doi) doiGroups++;
            if (group.recommended()) recommended++;
            if (group.rows().stream().map(o -> o.row().channel()).distinct().count() > 1) cross++;
            for (var member : group.rows()) {
                if (!member.reasons().isEmpty()) hitRows++;
                termHits += member.reasons().size();
            }
        }
        return new Result(items, conflicts, families, new Stats(doiGroups, cross, recommended, hitRows, termHits));
    }

    /** 把结构化快照翻译为原有报告格式。
     * @param result 已完成的分组
     * @param out 命令输出流 */
    static void print(Result result, PrintStream out) {
        for (var group : result.groups()) {
            var rows = group.rows();
            boolean hasHit = group.recommended();
            var first = rows.getFirst().row();
            String name = first.doi().isEmpty() ? first.channel().label + "[" + first.recordId() + "]" : first.doi();
            out.printf("%n身份组 %s | %s | %d 条发现%n", name, hasHit ? "推荐" : "未命中", rows.size());
            for (var observation : rows) {
                var row = observation.row();
                var reasons = observation.reasons();
                out.printf("  %s[%s] 自身 DOI %s | %s | 命中 %s%n", row.channel().label, row.recordId(),
                        row.doi().isEmpty() ? "缺失" : row.doi(), String.join(" / ", row.titles()),
                        reasons.isEmpty() ? "无" : String.join("、", reasons));
                if (!row.version().isEmpty() || !row.versionIndex().isEmpty() || !row.conceptDoi().isEmpty()) {
                    out.printf("    版本标签 [%s]，版本序号 [%s]，概念 DOI [%s]%n",
                            row.version(), row.versionIndex(), row.conceptDoi());
                }
                for (var relation : row.relations()) {
                    out.printf("    %s → %s%n", relation.type(), relation.doi());
                }
            }
        }
        for (var family : result.families()) {
            out.printf("同概念的不同版本：%s → %s（%d 个已观察自身 DOI）%n",
                    family.concept(), family.versions(), family.versions().size());
        }
        for (var conflict : result.conflicts()) {
            var local = conflict.local();
            var names = conflict.keys().stream().map(key -> key instanceof Doi doi ? doi.name() : "缺 DOI").toList();
            out.printf("身份冲突：%s[%s] 对应 %s%n", local.channel().label, local.id(), names);
        }
        var stats = result.stats();
        out.printf("%n成功批次合计：命中记录 %d，逐词命中次数 %d%n", stats.hitRows(), stats.termHits());
        out.printf("自身 DOI 身份组 %d，跨来源重复组 %d，缺 DOI 保守身份组 %d，推荐候选组 %d%n",
                stats.doiGroups(), stats.cross(), result.groups().size() - stats.doiGroups(), stats.recommended());
    }
}
