/* 分页证据：为两个平台和保存命令识别整页重放。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * 标识整页的成员。用排序后的只读副本比较两页，即使次序或已知 ID 的标题变了也能识别重放。
 * @param ids 本页所有可辨认的原始 ID，包括后来会因其他字段不合格而跳过的记录
 * @param unidentified 没有合法 ID 的元素以 JSON 文本参与重复页检查，与真正的 ID 分开存放
 */
record PageMembers(List<String> ids, List<String> unidentified) {
    /** 仅排序识别重放的副本，业务记录和跳过诊断始终保留返回时的顺序。
     * @param ids 全部可辨认的 ID，重复出现也保留
     * @param unidentified 没有可辨认 ID 的原始元素 */
    PageMembers {
        ids = ids.stream().sorted().toList();
        unidentified = unidentified.stream().sorted().toList();
    }

    /** 先读取所有原始标识，即使该行随后因其他字段无效而跳过，也参与重放检查。
     * @param rows 平台原始数组
     * @param identify 从 id 节点生成平台比较值，无法辨认时返回 null
     * @return 只用于分页核验的成员快照 */
    static PageMembers read(JsonNode rows, Function<JsonNode, String> identify) {
        var ids = new ArrayList<String>();
        var unknown = new ArrayList<String>();
        for (var row : rows) {
            String id = identify.apply(row.path("id"));
            if (id == null) {
                unknown.add(row.toString());
            } else {
                ids.add(id);
            }
        }
        return new PageMembers(ids, unknown);
    }
}
