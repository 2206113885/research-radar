/* 采集模块：在已有 SourcePage 之外，保留跨页核验需要的两项原始证据。 */
package researchradar;

import java.util.OptionalInt;

/** 平台方言已经由适配器解释，收集器只需使用整数页号。
 * @param page 映射后仍按输入顺序保留的候选和诊断
 * @param members 筛选前的整页成员，含被跳过的行
 * @param next 响应链接中的下一页号 */
record NumberedPage(SourcePage page, PageMembers members, OptionalInt next) {}
