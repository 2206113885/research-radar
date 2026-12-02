/* 适配模块：统一处理两个 JSON 方言中的可选文本和有向版本关系。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 只在来源适配阶段访问 JSON 字段，将不可变的原始值交给领域对象。 */
final class CandidateFields {
    /** DataCite 明确定义的四种版本方向，两个平台用相同词汇。 */
    private static final Set<String> VERSION_TYPES =
            Set.of("IsVersionOf", "HasVersion", "IsNewVersionOf", "IsPreviousVersionOf");

    /** 无实例状态。 */
    private CandidateFields() {}

    /** @param row 字段的父对象
     * @param key 可选属性名
     * @return 文本原文，缺键、null 或空白时为空串
     * @throws IllegalArgumentException 已提供非文本值 */
    static String text(JsonNode row, String key) {
        return readText(row.path(key), key);
    }

    /** 读一个文本属性，空白、null 和缺键统一为空串，实质内容保留原文。
     * @param value 已定位到的字段节点，也可能是缺失节点
     * @param field 出错时显示的字段路径
     * @return 可为空的原文
     * @throws IllegalArgumentException 已提供的值并非文本 */
    static String readText(JsonNode value, String field) {
        if (value.isMissingNode() || value.isNull()) {
            return "";
        }
        if (!value.isTextual()) {
            throw new IllegalArgumentException(field + " 需要字符串");
        }
        return value.textValue().isBlank() ? "" : value.textValue();
    }

    /** @param raw 平台 DOI 字段的原文
     * @return 经基本语法核验的原文，可缺失
     * @throws IllegalArgumentException 字段有值但无法解释为 DOI 名称 */
    static String doi(String raw) {
        if (!raw.isEmpty() && !DoiIdentity.isName(raw)) {
            throw new IllegalArgumentException("DOI 名称无效：" + raw);
        }
        return raw;
    }

    /** 将平台各自的属性名映射成同方向的关系；其他类型的关联与本轮版本无关。
     * @param entries 平台关联数组，允许缺键
     * @param scheme 标识符类型的键
     * @param relation 关系类型的键
     * @param identifier 目标名称的键
     * @return 按出现顺序保留显式声明的 DOI 版本关系 */
    static List<DatasetCandidate.VersionRelation> relations(JsonNode entries, String scheme, String relation,
                                                            String identifier) {
        var result = new ArrayList<DatasetCandidate.VersionRelation>();
        if (!entries.isMissingNode() && !entries.isNull() && !entries.isArray()) {
            throw new IllegalArgumentException("版本关系需要数组");
        }
        for (var entry : entries) {
            if (!entry.isObject()) {
                throw new IllegalArgumentException("版本关系条目需要对象");
            }
            String type = text(entry, relation);
            if ("DOI".equalsIgnoreCase(text(entry, scheme)) && VERSION_TYPES.stream().anyMatch(type::equalsIgnoreCase)) {
                String target = doi(text(entry, identifier));
                if (target.isEmpty()) {
                    throw new IllegalArgumentException(identifier + " 缺少版本关系的目标 DOI");
                }
                result.add(new DatasetCandidate.VersionRelation(type, target));
            }
        }
        return result;
    }
}
