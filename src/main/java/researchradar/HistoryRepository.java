/* 历史存储边界：扫描只提交完整采集批次，锁和序列化由实现负责。 */
package researchradar;

import java.io.IOException;
import java.time.Clock;

/** 将领域对象与持久化技术解耦。两种实现都在各自的锁内调用 HistoryComparison。 */
interface HistoryRepository {
    /** @return 经完整性校验的有序历史 @throws IOException 无法读取或重组历史 */
    CandidateHistory load() throws IOException;

    /** @param batch 通过双源采集条件的同一份分组
     * @param clock 持锁后取得观察时间，避免等待锁使时间顺序倒置
     * @return 已确认提交的历史及其变化明细
     * @throws IOException 读取、比较、保存或确认提交失败 */
    HistoryComparison save(CandidateGroups.Result batch, Clock clock) throws IOException;

    /** 提交请求与服务端确认之间的通信故障需要由操作者重新核对数据库。 */
    final class UnconfirmedCommit extends IOException {
        /** 异常序列化版本。 */
        private static final long serialVersionUID = 1L;
        /** @param message 核对提示 @param cause 存储层提供的原始诊断 */
        UnconfirmedCommit(String message, Exception cause) {
            super(message, cause);
        }
    }

    /** 已知 COMMIT 成功，后续关闭连接报错。保留明细以便仍能发布报告和部分成功状态。 */
    final class CommittedCleanupFailure extends IOException {
        /** 异常的序列化版本。 */
        private static final long serialVersionUID = 1L;
        /** 刚收到提交确认的内存结果。 */
        final transient HistoryComparison result;
        /** @param message 清理故障的诊断 @param result 已提交的比较 @param cause 关闭连接时的异常 */
        CommittedCleanupFailure(String message, HistoryComparison result, Exception cause) {
            super(message, cause);
            this.result = result;
        }
    }
}
