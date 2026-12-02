/* 解析模块：通过平台结构校验的 JSON 数组在此暂存，业务调用方只取得 SourcePage。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.function.Function;

/** 平台解析器与适配器之间的包内中间结果。JSON 树只在映射期间使用。
 * @param rows 已核验的响应数组
 * @param total 平台总数或下界
 * @param exact 是否为精确总数
 * @param nextHint 平台下一页提示，缺失为空字符串 */
record MetadataPage(JsonNode rows, long total, boolean exact, String nextHint) {
    /** @return 首页报告只需判断信号是否存在 */
    boolean hasNext() {
        return !nextHint.isEmpty();
    }

    /** 对每条输入独立应用平台转换规则，单条错误可以按序号回查。
     * @param convert 当前适配器的转换方法
     * @return 只包含领域值与诊断的首页快照 */
    SourcePage candidates(Function<JsonNode, DatasetCandidate> convert) {
        return map(rows, total, exact, hasNext(), convert);
    }

    /** 顺序映射一个已验证的原始数组；平台的后页链接由各适配器独立解释。
     * @param rows 当前页的原始记录
     * @param total 平台计数
     * @param exact 计数是否精确
     * @param hasNext 是否观察到后页信号
     * @param convert 当前平台的字段映射
     * @return 候选及逐条跳过原因 */
    static SourcePage map(JsonNode rows, long total, boolean exact, boolean hasNext,
                          Function<JsonNode, DatasetCandidate> convert) {
        var candidates = new ArrayList<DatasetCandidate>();
        var skipped = new ArrayList<String>();
        for (int i = 0; i < rows.size(); i++) {
            try {
                candidates.add(convert.apply(rows.get(i)));
            } catch (IllegalArgumentException invalid) {
                skipped.add("第 " + (i + 1) + " 条：" + invalid.getMessage());
            }
        }
        return new SourcePage(total, exact, hasNext, candidates, skipped);
    }
}
