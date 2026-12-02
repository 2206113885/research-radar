/* 只读业务接口：双源命令按同一契约请求首页。 */
package researchradar;

import java.io.IOException;
import java.util.List;

/** 描述一个来源对预览命令承担的职责，具体客户端由各适配器组合持有。 */
interface DatasetSource {
    /** @return 发现渠道及其创建时间语义，可在请求失败时标识来源 */
    DatasetCandidate.Channel channel();

    /** 在指定窗口发出一次首页查询，页容量为 25。
     * @param keywords 本次配置的有序关键词快照
     * @param window 本次命令固定的 UTC 闭区间
     * @return 有效候选、逐条诊断与页级统计
     * @throws IOException 传输或整页结构错误 */
    SourcePage fetchFirstPage(List<String> keywords, ScanWindow window) throws IOException;
}
