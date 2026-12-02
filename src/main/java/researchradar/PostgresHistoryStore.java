/* 数据库 Repository：读取、保存和发布各自打开独立连接，网络分页不占数据库事务。 */
package researchradar;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Map;

/** 每次操作独占一个 JDBC 会话，退出即关闭。配置只用于连接，不进入日志或简报。 */
final class PostgresHistoryStore implements HistoryRepository {
    /** 控制台提供的本机连接配置；测试使用独立库和随机 schema。 */
    private final Map<String, String> env;

    /** @param env 当前进程的环境，仅在数据库操作开始时解析配置 */
    PostgresHistoryStore(Map<String, String> env) { this.env = Map.copyOf(env); }

    /** @param connection 由本次操作拥有的连接 @return 绑定到指定 schema 的会话 */
    private HistoryDatabase database(Connection connection) throws SQLException {
        return new HistoryDatabase(connection, env.getOrDefault("RADAR_DB_SCHEMA", "research_radar"));
    }

    /** @return 八张表在一个查询快照中的有序历史 @throws IOException 无法连接或还原 */
    @Override public CandidateHistory load() throws IOException {
        try (var connection = DatabaseCommand.connect(env)) {
            return database(connection).read();
        } catch (SQLException | RuntimeException failure) {
            throw new IOException("数据库读取失败：" + failure.getMessage(), failure);
        }
    }

    /** @param batch 已完成的双端批次 @param clock 持锁后读取的时钟
     * @return 本次提交的比较结果 @throws IOException 存储失败或提交后的清理失败 */
    @Override public HistoryComparison save(CandidateGroups.Result batch, Clock clock, ScanRun run, ScanWindow window)
            throws IOException {
        HistoryComparison committed = null;
        try (var connection = DatabaseCommand.connect(env)) {
            committed = database(connection).save(batch, clock, run, window);
        } catch (UnconfirmedCommit failure) {
            throw new UnconfirmedCommit("数据库提交结果不确定，请使用 --db-run " + run.id + " 核对", failure);
        } catch (SQLException | RuntimeException failure) {
            if (committed != null) throw new CommittedCleanupFailure("历史已提交，关闭数据库连接失败："
                    + failure.getMessage(), committed, failure);
            throw new IOException("数据库保存失败：" + failure.getMessage(), failure);
        }
        return committed;
    }

    /** Web 恢复只接受标识与进程确定的目录，在独立自动提交连接上核验文件并登记。
     * @param id 运行主键 @param reports 启动目录下的固定路径
     * @throws SQLException 数据库未就绪或访问失败 @throws IOException 原文缺失、文件冲突或发布未确认 */
    void recover(String id, Path reports) throws SQLException, IOException {
        try (var connection = DatabaseCommand.connect(env)) {
            var db = database(connection);
            db.requireImported();
            new RunLedger(connection).recover(id, reports);
        } catch (IllegalArgumentException invalid) {
            throw new SQLException("数据库配置不可用", "08001", invalid);
        }
    }

    /** 首次发布与事后恢复共用相同的数据库读取和文件核验逻辑。 */
    @Override public void publish(Path path, ScanRun run, ScanWindow window, HistoryComparison result)
            throws IOException {
        try (var connection = DatabaseCommand.connect(env)) {
            database(connection).runs().recover(run.id, path.getParent());
        } catch (SQLException failure) {
            throw new IOException("请使用 --db-recover-report " + run.id + " 核对简报：" + failure.getMessage(), failure);
        }
    }
}
