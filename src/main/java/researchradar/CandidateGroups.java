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
    private sealed interface Identity permits Doi, Local {}

    /** @param name 按 ASCII 规则折叠的自身 DOI */
    private record Doi(String name) implements Identity {}

    /** @param channel 发现渠道
     * @param id 平台内部 ID 原文 */
    private record Local(DatasetCandidate.Channel channel, String id) implements Identity {}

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
            Identity key = row.doi().isEmpty() ? local : new Doi(DoiIdentity.key(row.doi()));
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

    /** 输出原始拼写、方向与逐条理由，概念自身出现时也只按它的自身 DOI 归组。
     * @param out 命令输出流 */
    void print(PrintStream out) {
        int doiGroups = 0;
        int cross = 0;
        int recommended = 0;
        int hitRows = 0;
        int termHits = 0;
        for (var entry : groups.entrySet()) {
            var rows = entry.getValue();
            boolean hasHit = rows.stream().anyMatch(o -> !o.reasons().isEmpty());
            if (hasHit) {
                recommended++;
            }
            if (entry.getKey() instanceof Doi) {
                doiGroups++;
            }
            if (rows.stream().map(o -> o.row().channel()).distinct().count() > 1) {
                cross++;
            }
            var first = rows.getFirst().row();
            String name = first.doi().isEmpty() ? first.channel().label + "[" + first.recordId() + "]" : first.doi();
            out.printf("%n身份组 %s | %s | %d 条发现%n", name, hasHit ? "推荐" : "未命中", rows.size());
            for (var observation : rows) {
                var row = observation.row();
                var reasons = observation.reasons();
                if (!reasons.isEmpty()) {
                    hitRows++;
                    termHits += reasons.size();
                }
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
        versionsByConcept.forEach((concept, versions) -> {
            if (versions.size() > 1) {
                out.printf("同概念的不同版本：%s → %s（%d 个已观察自身 DOI）%n", concept, versions, versions.size());
            }
        });
        claims.forEach((local, keys) -> {
            if (keys.size() > 1) {
                var names = keys.stream().map(key -> key instanceof Doi doi ? doi.name() : "缺 DOI").toList();
                out.printf("身份冲突：%s[%s] 对应 %s%n", local.channel().label, local.id(), names);
            }
        });
        out.printf("%n成功批次合计：命中记录 %d，逐词命中次数 %d%n", hitRows, termHits);
        out.printf("自身 DOI 身份组 %d，跨来源重复组 %d，缺 DOI 保守身份组 %d，推荐候选组 %d%n",
                doiGroups, cross, groups.size() - doiGroups, recommended);
    }
}
