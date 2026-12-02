/* 单页模型：适配器返回统一统计，由预览命令读取。 */
package researchradar;

import java.util.List;

/** 一次成功单页响应的业务结果。
 * @param total 平台精确数或下界
 * @param exact 总数是否精确，缺失计数只保证下界零
 * @param hasNext 响应声明的后页信号
 * @param candidates 有效候选，按原始顺序保留重复出现的条目
 * @param skipped 原数组中未通过校验的序号和原因 */
record SourcePage(long total, boolean exact, boolean hasNext, List<DatasetCandidate> candidates,
                  List<String> skipped) {
    /** 固定有效项和诊断，防止报告阶段改变统计依据。 */
    SourcePage {
        candidates = List.copyOf(candidates);
        skipped = List.copyOf(skipped);
    }

    /** @return 单页实际取得的条数，每个元素恰好计入其中一组 */
    int received() {
        return candidates.size() + skipped.size();
    }
}
