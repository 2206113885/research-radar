/* 历史存储边界：扫描只提交完整采集批次，锁和序列化由实现负责。 */
package researchradar;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;

/** 将领域对象与持久化技术解耦。两种实现都在各自的锁内调用 HistoryComparison。 */
interface HistoryRepository {
    /** @return 经完整性校验的有序历史 @throws IOException 无法读取或重组历史 */
    CandidateHistory load() throws IOException;

    /** @param batch 通过双源采集条件的同一份分组
     * @param clock 持锁后取得观察时间，避免等待锁使时间顺序倒置
     * @param run 运行标识、词表与来源证据
     * @param window 两源共用的固定查询窗口
     * @return 已确认提交的历史及其变化明细
     * @throws IOException 读取、比较、保存或确认提交失败 */
    HistoryComparison save(CandidateGroups.Result batch, Clock clock, ScanRun run, ScanWindow window) throws IOException;

    /** 文件后端使用刚提交的明细生成简报。数据库后端从持久化的运行事件发布同名文件。
     * @param path 启动目录下的本轮目标
     * @param run 运行标识与分页证据
     * @param window 采集窗口
     * @param result 已确认提交的结果
     * @throws IOException 发布失败 */
    default void publish(Path path, ScanRun run, ScanWindow window, HistoryComparison result)
            throws IOException {
        ScanRun.writeNew(path, ResearchBrief.render(run, window, result));
    }

    /** 提交请求与服务端确认之间的通信故障需要由操作者重新核对数据库。 */
    final class UnconfirmedCommit extends IOException {
        /** 异常序列化版本。 */
        private static final long serialVersionUID = 1L;
        /** @param message 核对提示 @param cause 存储层提供的原始诊断 */
        UnconfirmedCommit(String message, Exception cause) {
            super(message, cause);
        }
    }

    /** 文件已经发布且字节一致，登记发布确认时 JDBC 未能返回成功。
     * 日志可据此保留文件路径，恢复命令仍会再核验一次。 */
    final class UnconfirmedPublication extends IOException {
        /** 异常的序列化版本。 */
        private static final long serialVersionUID = 1L;
        /** @param cause 文件核验后发生的数据库故障 */
        UnconfirmedPublication(Exception cause) {
            super("文件已核验，数据库发布状态待核对：" + cause.getMessage(), cause);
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
