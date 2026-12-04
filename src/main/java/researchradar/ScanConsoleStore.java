/* 统一扫描账本：记录接纳、实际起止和各来源进度。平台等待期间不打开数据库事务。 */
package researchradar;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import static researchradar.HistoryDatabase.JSON;

/** 接纳连接持有会话锁；连接消失后，半途记录只读投影为待确认或未执行。 */
final class ScanConsoleStore {
    /** 固定数据库配置与具名 schema，同一库中的不同项目互不阻塞。 */
    private final Map<String, String> env;
    private final String schema;

    /** 同一 schema 上已有统一任务。CLI 与 Web 均可识别相同准入结果。 */
    static final class Busy extends IllegalStateException {
        private static final long serialVersionUID = 1L;
    }

    /** @param env 进程的本机 JDBC 配置 */
    ScanConsoleStore(Map<String, String> env) {
        this.env = Map.copyOf(env);
        schema = env.getOrDefault("RADAR_DB_SCHEMA", "research_radar");
    }

    /** @return 已设置 JDBC 时限并确认模型 10 的连接，调用者负责关闭 */
    private Connection open() throws SQLException {
        Connection connection;
        try { connection = DatabaseCommand.connect(env); }
        catch (IllegalArgumentException e) { throw new SQLException("扫描数据库配置无效", "08001", e); }
        try {
            new HistoryDatabase(connection, schema);
            try (var sql = connection.createStatement()) {
                sql.execute("SET lock_timeout='3s'");
                sql.execute("SET statement_timeout='30s'");
                try (var row = sql.executeQuery("SELECT format_version FROM migration_state WHERE singleton")) {
                    if (!row.next() || row.getInt(1) < 10 || row.getInt(1) > HistoryDatabase.MODEL_VERSION)
                        throw new SQLException("统一扫描需要模型 10", "P0049");
                }
            }
            return connection;
        } catch (SQLException | RuntimeException failure) {
            try { connection.close(); } catch (SQLException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }

    /** 在发送任何平台请求前登记一次接纳。锁覆盖统一 Web 和 CLI，历史事务使用各自的连接。 */
    Connection accept(ScanConsole.Task task) throws SQLException, IOException {
        var connection = open();
        try {
            if (task.plan().sources().stream().anyMatch(strategy -> strategy.source().dataset()))
                new HistoryDatabase(connection, schema).requireImported();
            try (var lock = connection.createStatement();
                 var row = lock.executeQuery("SELECT pg_try_advisory_lock(514902, hashtext(current_schema()))")) {
                if (!row.next() || !row.getBoolean(1)) throw new Busy();
            }
            try (var lock = connection.prepareStatement("SELECT pg_advisory_lock(hashtextextended(?::text, 514902))")) {
                lock.setObject(1, task.id());
                lock.execute();
            }
            try (var insert = connection.prepareStatement("""
                    INSERT INTO scan_console_task(id,trigger_kind,accepted_at,plan,steps) VALUES (?,?,?,?::jsonb,?::jsonb)
                    """)) {
                insert.setObject(1, task.id());
                insert.setString(2, task.triggerKind());
                insert.setTimestamp(3, Timestamp.from(task.acceptedAt()));
                insert.setString(4, JSON.writeValueAsString(task.plan()));
                insert.setString(5, JSON.writeValueAsString(task.steps()));
                insert.executeUpdate();
            }
            return connection;
        } catch (SQLException | IOException | RuntimeException failure) {
            try { connection.close(); } catch (SQLException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }

    /** 单条自动提交语句更新当前快照。失败时后台停止继续请求，由最近已记录进度供重启核对。 */
    void update(Connection connection, ScanConsole.Task task) throws SQLException, IOException {
        try (var update = connection.prepareStatement("""
                UPDATE scan_console_task SET started_at=?,ended_at=?,steps=?::jsonb WHERE id=?
                """)) {
            update.setTimestamp(1, task.startedAt() == null ? null : Timestamp.from(task.startedAt()));
            update.setTimestamp(2, task.endedAt() == null ? null : Timestamp.from(task.endedAt()));
            update.setString(3, JSON.writeValueAsString(task.steps()));
            update.setObject(4, task.id());
            if (update.executeUpdate() != 1) throw new SQLException("统一扫描任务记录缺失");
        }
    }

    /** 单页读取与精确查找共用投影。探测任务会话锁只持续到这条语句结束。 */
    private static final String PROJECTION = """
            SELECT id,trigger_kind,accepted_at,started_at,ended_at,plan,steps,
                   CASE WHEN ended_at IS NULL THEN NOT pg_try_advisory_xact_lock(hashtextextended(id::text,514902))
                        ELSE false END AS live
            FROM scan_console_task
            """;

    /** @return 指定任务和来源详情，保持旧事件的原始运行主键 */
    ScanConsole.Task get(UUID id) throws SQLException, IOException {
        try (var connection = open(); var query = connection.prepareStatement(PROJECTION + " WHERE id=?")) {
            query.setObject(1, id);
            try (var row = query.executeQuery()) {
                if (!row.next()) throw new NoSuchElementException();
                return read(row);
            }
        }
    }

    /** 近期记录分页，返回完整范围和来源状态，供用户检查历史覆盖。 */
    ScanConsole.History list(int page) throws SQLException, IOException {
        try (var connection = open(); var query = connection.prepareStatement("""
                SELECT id,trigger_kind,accepted_at,started_at,ended_at,plan,
                       (SELECT jsonb_agg(step - 'result' || jsonb_build_object('result', NULL) ORDER BY n)
                        FROM jsonb_array_elements(steps) WITH ORDINALITY AS s(step,n)) AS steps,
                       CASE WHEN ended_at IS NULL THEN NOT pg_try_advisory_xact_lock(hashtextextended(id::text,514902))
                            ELSE false END AS live
                FROM scan_console_task ORDER BY accepted_at DESC,id DESC LIMIT 21 OFFSET ?
                """)) {
            query.setLong(1, page * 20L);
            try (var rows = query.executeQuery()) {
                var tasks = new ArrayList<ScanConsole.Task>();
                while (rows.next()) tasks.add(read(rows));
                boolean more = tasks.size() > 20;
                if (more) tasks.removeLast();
                return new ScanConsole.History(List.copyOf(tasks), more);
            }
        }
    }

    /** 已离开任务会话的在途步骤保持结果待确认，等待步骤保持尚未扫描。 */
    private static ScanConsole.Task read(java.sql.ResultSet row) throws SQLException, IOException {
        var plan = JSON.readValue(row.getString("plan"), ScanPlan.class);
        var steps = List.of(JSON.readValue(row.getString("steps"), ScanConsole.Step[].class));
        Instant started = instant(row, "started_at");
        Instant ended = instant(row, "ended_at");
        boolean live = row.getBoolean("live");
        if (ended == null && !live) steps = steps.stream().map(ScanConsole.Step::abandoned).toList();
        return new ScanConsole.Task(row.getObject("id", UUID.class), row.getString("trigger_kind"),
                instant(row, "accepted_at"), started, ended, plan, steps,
                ScanConsole.state(started, ended, live, steps));
    }

    /** JDBC 以带时区列取回同一 UTC 时间点，尚未发生的阶段保持 null。 */
    private static Instant instant(java.sql.ResultSet row, String column) throws SQLException {
        var value = row.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
