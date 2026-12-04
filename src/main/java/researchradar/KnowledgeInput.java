/* 知识库写入的正文白名单。只有新增编辑接口使用此值。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import static researchradar.KnowledgeTarget.invalid;

/** 按动作验证字段，规范化名称，保留 Markdown 原始换行和内部空格。 */
record KnowledgeInput(JsonNode json) {
    /** 正文上限先于 JSON 解析和 JDBC。 */
    static final int MAX_BYTES = 32_768;
    static final List<String> STATES = List.of("待评估","调研中","准备实验","研究中","暂缓","放弃","已完成");

    /** @return 严格 UTF-8、单对象、至多九个标量字段 */
    static KnowledgeInput parse(byte[] body) {
        if (body.length < 2 || body.length > MAX_BYTES) throw invalid("知识库 JSON 大小无效");
        try {
            String raw = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
            var root = HistoryDatabase.JSON.readTree(raw);
            if (root == null || !root.isObject() || root.size() > 9) throw invalid("需要有界 JSON 对象");
            for (var value : root) if (!value.isTextual() && !value.isBoolean() && !value.isIntegralNumber())
                throw invalid("字段仅接受文本、整数或布尔值");
            return new KnowledgeInput(root);
        } catch (IOException malformed) { throw invalid("JSON 或 UTF-8 无效"); }
    }

    /** @return 当前受控写入动作 */
    String action() { return text("action",24,true); }

    /** 验证未知键与必填键。可选身份使用显式空字符串，由相应分支解释。 */
    void fields(String... names) {
        Set<String> fields = new HashSet<>(List.of(names));
        fields.add("action");
        json.fieldNames().forEachRemaining(name -> { if (!fields.remove(name)) throw invalid("存在未允许的字段"); });
        if (!fields.isEmpty()) throw invalid("缺少必需字段");
    }

    /** @return 验证长度和控制字符后的 UTF-8 文本 */
    String text(String name,int length,boolean required) {
        var value = json.path(name);
        if (!value.isTextual()) throw invalid("字段需要文本");
        String text = required ? value.textValue().strip() : value.textValue();
        if (text.codePointCount(0,text.length()) > length || required && text.isEmpty()
                || text.codePoints().anyMatch(cp -> Character.isISOControl(cp) && cp!='\t' && cp!='\r' && cp!='\n'
                    || cp>=0xD800 && cp<=0xDFFF || required && (cp=='\r' || cp=='\n' || cp=='\t')))
            throw invalid("文本长度或控制字符无效");
        return text;
    }

    /** @return 固定 UUID，选填值显式使用空串 */
    UUID id(String name,boolean required) {
        String value = text(name,36,required);
        return value.isEmpty() ? null : KnowledgeTarget.uuid(value);
    }

    /** @return 零基选题位置 */
    int position() {
        var value = json.path("position");
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue()<0 || value.intValue()>2)
            throw invalid("选题位置无效");
        return value.intValue();
    }

    /** @return 用户明确选择的布尔状态 */
    boolean flag(String name) {
        var value = json.path(name);
        if (!value.isBoolean()) throw invalid("字段需要布尔值");
        return value.booleanValue();
    }
}
