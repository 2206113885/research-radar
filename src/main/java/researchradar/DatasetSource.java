/* 只读业务接口：双源命令按同一契约请求首页或编号页。 */
package researchradar;

import java.io.IOException;
import java.util.List;

/** 描述一个来源对预览命令承担的职责，具体客户端由各适配器组合持有。 */
interface DatasetSource {
    /** @return 发现渠道及其创建时间语义，可在请求失败时标识来源 */
    DatasetCandidate.Channel channel();

    /** @return 多页扫描采用的固定页容量 */
    int pageSize();

    /** @return 该来源的逻辑页预算 */
    int maxPages();

    /** 取得一张编号页及其原始身份、下一页证据。适配器自行组装平台查询。
     * @param keywords 本轮只读词表
     * @param window 本轮唯一 UTC 窗口
     * @param budget 同一来源共享的请求与耗时预算
     * @param number 本地从 1 开始的连续页号
     * @return 供分页策略和命中分组分别使用的页级结果
     * @throws IOException 任何传输、结构或链接解析错误 */
    NumberedPage fetchPage(List<String> keywords, ScanWindow window, int number, RequestBudget budget) throws IOException;

    /** 在指定窗口发出一次首页查询，页容量为 25。
     * @param keywords 本次配置的有序关键词快照
     * @param window 本次命令固定的 UTC 闭区间
     * @return 有效候选、逐条诊断与页级统计
     * @throws IOException 传输或整页结构错误 */
    SourcePage fetchFirstPage(List<String> keywords, ScanWindow window) throws IOException;
}
