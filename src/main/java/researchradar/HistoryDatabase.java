/* 关系存储模块：封装一个 JDBC 会话的项目 schema、事务边界及完整历史重组。 */
package researchradar;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.Clock;

/** 关系历史会话。调用者拥有连接；初始化、导入和扫描分别提交事务。 */
final class HistoryDatabase {
    /** 论文模块和新建数据库使用的当前模型。 */
    static final int MODEL_VERSION = 11;
    /** 数据集读写从模型 2 起兼容，配置页报告此下界。 */
    static final int DATASET_MIN_VERSION = 2;
    /** 与 JSON 历史使用相同的严格映射规则，特别是 Instant 和带类型的身份键。 */
    static final ObjectMapper JSON = CandidateHistoryStore.mapper();
    /** 一个命令独占一个会话，避免跨线程共享事务。 */
    private final Connection connection;
    /** 受限标识符，唯一需要出现在 DDL 文本中的配置项。 */
    private final String schema;

    /** @param connection 本机数据库连接
     * @param schema 项目命名空间，限定前缀以防误用系统或公共 schema
     * @throws SQLException 无法设置会话的命名空间 */
    HistoryDatabase(Connection connection, String schema) throws SQLException {
        if (!schema.matches("research_radar(?:_[a-z0-9_]+)?") || schema.length() > 63)
            throw new IllegalArgumentException("schema 需要 research_radar 或带小写后缀的项目名称，最多 63 字节");
        this.connection = connection;
        this.schema = schema;
        try (var statement = connection.prepareStatement("SELECT set_config('search_path', ?, false)")) {
            statement.setString(1, schema + ", pg_temp");
            statement.execute();
        }
    }

    /** @param name 随 JAR 分发的固定 SQL 资源
     * @return 按 UTF-8 读取的完整语句，包括中文注释
     * @throws IOException 缺失或不能读取资源 */
    static String sql(String name) throws IOException {
        try (var input = HistoryDatabase.class.getResourceAsStream("/researchradar/db/" + name)) {
            if (input == null) throw new IOException("缺少数据库资源 " + name);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 锁内工作的结果可以是迁移标记，也可以是提交批次的完整变化明细。 */
    private interface Work<T> {
        /** @return 待事务提交的结果 @throws SQLException 数据库失败 @throws IOException 领域回读失败 */
        T execute() throws SQLException, IOException;
    }

    /** @param work 必须在同一事务内执行的读取、核验及写入
     * @return 已收到提交确认的结果；连接仍由调用者管理
     * @throws IOException 领域核对失败或提交结果不确定
     * @throws SQLException 建立事务或执行语句失败 */
    private <T> T transaction(Work<T> work) throws SQLException, IOException {
        if (!connection.getAutoCommit()) throw new SQLException("历史写入需要独立的自动提交连接");
        connection.setAutoCommit(false);
        T result;
        try {
            // 等待另一写者时限制占用时间；SET LOCAL 随本次事务结束而失效。
            try (var settings = connection.createStatement()) {
                settings.execute("SET LOCAL lock_timeout = '3s'");
                settings.execute("SET LOCAL statement_timeout = '30s'");
            }
            result = work.execute();
        } catch (SQLException | IOException | RuntimeException failure) {
            try {
                connection.rollback();
                connection.setAutoCommit(true);
            } catch (SQLException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            throw failure;
        }
        try {
            connection.commit();
        } catch (SQLException failure) {
            // 服务端返回约束/事务回滚错误可确认未提交；失去确认时不推断服务端结果。
            String state = failure.getSQLState();
            if (state != null && (state.startsWith("23") || state.startsWith("40") && !state.equals("40003")))
                throw failure;
            throw new HistoryRepository.UnconfirmedCommit("数据库提交结果不确定，请通过独立连接核对已提交状态："
                    + failure.getMessage(), failure);
        }
        return result;
    }

    /** 迁移调用者可复用会话。收到提交成功后才恢复自动提交，清理失败单独说明。 */
    private boolean migration(Work<Boolean> work) throws SQLException, IOException {
        boolean changed = transaction(work);
        try {
            connection.setAutoCommit(true);
        } catch (SQLException failure) {
            throw new SQLException("事务已提交，恢复连接状态失败", failure);
        }
        return changed;
    }

    /** @return 是否新建项目 schema
     * @throws SQLException 已有同名非项目 schema 或建表失败
     * @throws IOException 建表资源缺失 */
    boolean initialize() throws SQLException, IOException {
        return migration(() -> {
            // 初始化尚无状态行可锁。事务级咨询锁按 schema 串行化两个首次启动者。
            try (var lock = connection.prepareStatement("SELECT pg_advisory_xact_lock(8252020, hashtext(?))")) {
                lock.setString(1, schema);
                lock.execute();
            }
            try (var query = connection.prepareStatement("SELECT to_regnamespace(?) IS NOT NULL")) {
                query.setString(1, schema);
                try (var rows = query.executeQuery()) {
                    rows.next();
                    if (rows.getBoolean(1)) {
                        read();
                        return false;
                    }
                }
            }
            try (var ddl = connection.createStatement()) {
                ddl.execute("CREATE SCHEMA " + schema);
                ddl.execute(sql("schema.sql"));
                ddl.execute(sql("runs.sql"));
                ddl.execute(sql("papers.sql"));
                ddl.execute(sql("fulltext.sql"));
                ddl.execute(sql("analysis.sql"));
                ddl.execute(sql("resources.sql"));
                ddl.execute(sql("relations.sql"));
                ddl.execute(sql("dataset-analysis.sql"));
                ddl.execute(sql("research-opportunities.sql"));
                ddl.execute(sql("scan-console.sql"));
                ddl.execute(sql("knowledge.sql"));
            }
            return true;
        });
    }

    /** 显式升级关系模型。先取表级排他锁，串行化多个升级者和仍持有状态行的旧写者。
     * @return 本次是否完成了从旧版本到 11 的转换
     * @throws SQLException 格式未知或任一 DDL 未成功
     * @throws IOException SQL 资源或历史回读失败 */
    boolean upgrade() throws SQLException, IOException {
        return migration(() -> {
            try (var ddl = connection.createStatement()) {
                ddl.execute("LOCK TABLE migration_state IN ACCESS EXCLUSIVE MODE");
                int version;
                try (var rows = ddl.executeQuery("SELECT format_version FROM migration_state WHERE singleton")) {
                    if (!rows.next()) throw new SQLException("项目迁移状态缺失");
                    version = rows.getInt(1);
                }
                if (version == MODEL_VERSION) return false;
                if (version < 1 || version >= MODEL_VERSION) throw new SQLException("无法升级未知关系模型版本 " + version);
                // 旧库只追加缺少的模块，保持导入标记、历史位置、事件及简报原文。
                if (version == 1) ddl.execute(sql("runs.sql"));
                if (version < 3) ddl.execute(sql("papers.sql"));
                if (version < 4) ddl.execute(sql("fulltext.sql"));
                if (version < 5) ddl.execute(sql("analysis.sql"));
                if (version < 6) ddl.execute(sql("resources.sql"));
                if (version < 7) ddl.execute(sql("relations.sql"));
                if (version < 8) ddl.execute(sql("dataset-analysis.sql"));
                if (version < 9) ddl.execute(sql("research-opportunities.sql"));
                if (version < 10) ddl.execute(sql("scan-console.sql"));
                ddl.execute(sql("knowledge.sql"));
                ddl.execute("ALTER TABLE migration_state DROP CONSTRAINT migration_state_format_version_check");
                ddl.execute("UPDATE migration_state SET format_version=11 WHERE singleton");
                ddl.execute("ALTER TABLE migration_state ADD CHECK (format_version=11)");
                read();
                return true;
            }
        });
    }

    /** @return 仅在当前格式已核实的会话中访问运行事件。 */
    RunLedger runs() throws SQLException {
        state(false);
        return new RunLedger(connection);
    }

    /** @param lock 导入时锁住状态行，等待中的会话随后看到前一事务的提交
     * @return 是否已完整导入过（包括有效的空历史）
     * @throws SQLException 未初始化或关系模型版本不匹配 */
    private boolean state(boolean lock) throws SQLException {
        String query = "SELECT imported FROM migration_state WHERE singleton AND format_version BETWEEN "
                + DATASET_MIN_VERSION + " AND " + MODEL_VERSION;
        try (var statement = connection.prepareStatement(lock ? query + " FOR UPDATE" : query);
             var rows = statement.executeQuery()) {
            if (!rows.next()) throw new SQLException("项目迁移状态缺失或版本不匹配，数据集需要关系模型 2 至 11；版本 1 请先执行 --db-upgrade", "55000");
            return rows.getBoolean(1);
        }
    }

    /** Web 查询在只读事务中复用格式检查，并要求历史已显式导入。
     * @throws SQLException 未初始化、版本不符或尚未完成导入 */
    void requireImported() throws SQLException {
        if (!state(false)) throw new SQLException("项目尚未显式导入历史", "55000");
    }

    /** @param input 从旧 JSON 严格读出的完整历史
     * @return 首次写入为 true，完全相同的重放为 false
     * @throws SQLException 数据库拒收字段、约束失败或目标冲突
     * @throws IOException 数据库回读不符合领域格式 */
    boolean importHistory(CandidateHistory input) throws SQLException, IOException {
        return migration(() -> {
            boolean imported = state(true);
            var previous = read();
            if (imported) {
                if (same(input, previous)) return false;
                throw new SQLException("目标历史冲突：已导入不同内容");
            }
            if (!previous.equals(CandidateHistory.empty())) throw new SQLException("未标记导入的目标已有历史");
            new HistoryRows(connection).append(previous, input);
            var restored = read();
            if (!same(input, restored)) throw new IOException("逐字段核对失败：数据库无法原样表示输入历史");
            try (var update = connection.prepareStatement("UPDATE migration_state SET imported=true WHERE singleton")) {
                if (update.executeUpdate() != 1) throw new SQLException("迁移状态写入失败");
            }
            return true;
        });
    }

    /** @param batch 事务外已完整采集的分组
     * @param run 持有本次 Run ID 和采集证据
     * @param window 实际使用的 UTC 窗口
     * @param clock 锁内生成观察时间
     * @return 已提交的比较明细，调用者随后关闭本次专用连接
     * @throws SQLException 无法加锁、尚未导入或写入失败
     * @throws IOException 领域数据、回读或提交确认失败 */
    HistoryComparison save(CandidateGroups.Result batch, Clock clock, ScanRun run, ScanWindow window)
            throws SQLException, IOException {
        // 等锁后的下一条 SELECT 要看到前一位写者刚提交的历史。
        connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        return transaction(() -> {
            if (!state(true)) throw new SQLException("请先用 --db-import-history 显式导入 v2 历史（可为空档）");
            var old = read();
            var observed = clock.instant();
            var comparison = HistoryComparison.compare(old, batch, observed);
            new HistoryRows(connection).append(old, comparison.history());
            new RunLedger(connection).insert(run, window, observed, comparison);
            if (!same(comparison.history(), read())) throw new IOException("增量回读逐字段核对失败");
            if (Thread.currentThread().isInterrupted()) throw new IOException("线程已中断，取消历史保存");
            return comparison;
        });
    }

    /** Java URI.equals 会折叠部分拼写，追加序列化树比较，以核实链接原文和所有数组位置。 */
    private static boolean same(CandidateHistory left, CandidateHistory right) {
        return left.equals(right) && JSON.valueToTree(left).equals(JSON.valueToTree(right));
    }

    /** @return 从八张业务表中的记录恢复的完整历史
     * @throws SQLException 查询失败或未初始化
     * @throws IOException 元数据字段、引用或纳秒无法还原 */
    CandidateHistory read() throws SQLException, IOException {
        state(false);
        try (var query = connection.prepareStatement(sql("read.sql")); var rows = query.executeQuery()) {
            rows.next();
            String gap = rows.getString(2);
            if (gap != null) throw new IOException("数据库位置编号不连续：" + gap);
            var tree = JSON.readTree(rows.getString(1));
            // PostgreSQL 只负责有序聚合，Java 在自己的 Instant 边界内精确恢复两端时刻。
            for (var entry : tree.path("candidates")) {
                for (var source : entry.path("sources")) {
                    for (var period : source.path("periods")) {
                        restoreInstant((ObjectNode) period, "firstSeen");
                        restoreInstant((ObjectNode) period, "lastSeen");
                    }
                }
            }
            return CandidateHistoryStore.decode(tree);
        }
    }

    /** 将数据库秒与纳秒对替换为 v2 的 ISO 字符串，大于微秒的余数也参与构造。 */
    private static void restoreInstant(ObjectNode period, String field) {
        var pair = period.get(field);
        period.put(field, Instant.ofEpochSecond(pair.get(0).longValue(), pair.get(1).intValue()).toString());
    }
}
