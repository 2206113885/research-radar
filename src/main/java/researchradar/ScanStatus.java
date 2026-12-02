/* 扫描业务对外的只读快照。CLI 与 Web 共用 ScanRun 记录的真实提交与发布结果。 */
package researchradar;

import java.time.Instant;
import java.util.Map;

/** 每次发布整份值，使读取线程可同时看见同一时点的来源、计数和三个独立的持久化结果。
 * @param runId 贯穿提交、简报与日志的标识
 * @param state 任务执行状态
 * @param stage 当前步骤，失败时保留首先失败的步骤
 * @param startedAt 创建本轮的 UTC 时刻
 * @param endedAt 所有步骤结束时的时刻，执行中为空
 * @param sources 已完成来源的分页证据及尚未完成来源的初始状态
 * @param historyStatus 历史事务的已知结果
 * @param counts 确认提交后才可提供的历史比较计数
 * @param reportStatus Markdown 发布结果
 * @param logStatus 本地 JSON 运行日志发布结果 */
record ScanStatus(String runId, State state, Stage stage, Instant startedAt, Instant endedAt,
                  Map<String, ScanRun.Source> sources, String historyStatus, HistoryComparison.Counts counts,
                  String reportStatus, String logStatus) {
    /** 保存来源字典的独立只读副本，调用者随后更新原表不会改变已交付的状态。 */
    ScanStatus {
        sources = Map.copyOf(sources);
    }

    /** COMMIT_UNKNOWN 保留服务端可能已经提交的事实；PARTIAL 表示已知已提交但后续步骤有错。 */
    enum State { ACCEPTED, RUNNING, SUCCEEDED, FAILED, PARTIAL, COMMIT_UNKNOWN }
    /** PRECONDITION 在打开任何采集连接之前执行。 */
    enum Stage { ACCEPTANCE, PRECONDITION, CONFIGURATION, COLLECTION, STORAGE, CLEANUP, REPORT, LOG, COMPLETE }
}
