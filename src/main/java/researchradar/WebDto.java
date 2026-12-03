/* HTTP 数据契约：记录类型声明响应字段，跨序列化器的存档对象只含 JSON 基本值。 */
package researchradar;

import java.util.List;
import java.util.Map;

/** 这些值只在查询接口使用，分页元数据、服务状态和错误消息均独立于历史文件格式。 */
final class WebDto {
    /** 命名空间无需创建对象。 */
    private WebDto() {}

    /** @param status 服务就绪状态 @param database 当前数据库依赖的状态 */
    record Health(String status, String database) {}
    /** @param code 稳定的机器可读代码 @param message 可直接显示的中文说明 */
    record Error(String code, String message) {}
    /** @param page 零基页号 @param size 请求容量 @param total 同一事务可见的总行数 @param items 有序结果 */
    record Page<T>(int page, int size, long total, List<T> items) {}
    /** @param id 本 schema 追加式组序号 @param doi 首来源首快照的原文，可为空串
     * @param title 同一快照首标题 @param sourceCount 渠道及平台 ID 证据条数
     * @param firstSeen 最早观察时刻 @param lastSeen 最近观察时刻，两者均为 UTC ISO 字符串
     * @param latestTitle 最近观察的代表快照首标题 @param latestTitleEvidence 可在详情中定位该标题的依据
     * @param channels 组内全部发现渠道 @param landingPage 最近标题对应快照的原始资源地址，可缺失 */
    record Candidate(int id, String doi, String title, long sourceCount, String firstSeen, String lastSeen,
                     String latestTitle, TitleEvidence latestTitleEvidence, List<String> channels, String landingPage) {}
    /** @param channel 渠道名 @param recordId 平台原始 ID @param sourceIndex 组内来源号
     * @param periodIndex 来源内观察时期号 @param snapshotIndex 该时期引用的来源内快照号（均零基） */
    record TitleEvidence(String channel, String recordId, int sourceIndex, int periodIndex, int snapshotIndex) {}
    /** @param id 候选组序号 @param identity 带 kind 的组键 @param sources 按建档顺序列出的来源证据
     * @param conflicts 与本组有关的多键声明（保留未收录目标） */
    record Detail(int id, Map<String, Object> identity, List<Source> sources, List<Map<String, Object>> conflicts) {}
    /** @param channel 发现渠道 @param recordId 平台原始身份 @param snapshots 原始元数据对象
     * @param periods 按时间排序、按编号引用本来源快照的观察时期 */
    record Source(String channel, String recordId, List<Map<String, Object>> snapshots, List<Period> periods) {}
    /** @param firstSeen 起始观察 @param lastSeen 最后确认 @param snapshots 零基快照引用 */
    record Period(String firstSeen, String lastSeen, List<Integer> snapshots) {}
    /** @param runId 已提交事件的主键 @param published 数据库登记的简报发布确认
     * @param startedAt 实际启动时间 @param observedAt 锁内历史观察时间
     * @param windowStart 查询下界 @param windowEnd 查询上界 @param counts 该次事件提交的计数 */
    record Run(String runId, boolean published, String startedAt, String observedAt, String windowStart,
               String windowEnd, Map<String, Object> counts) {}
    /** @param runId 事件原始标识 @param published 当前发布确认 @param event 保存时的结构化证据及变化 */
    record RunDetail(String runId, boolean published, Map<String, Object> event) {}
}
