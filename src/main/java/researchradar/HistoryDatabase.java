/* 关系存储模块：封装一个 JDBC 会话的项目 schema、事务边界及完整历史重组。 */
package researchradar;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;

/** 迁移仓库。调用者拥有连接并负责关闭；每次初始化或导入各有一个事务。 */
final class HistoryDatabase {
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
    private static String sql(String name) throws IOException {
        try (var input = HistoryDatabase.class.getResourceAsStream("/researchradar/db/" + name)) {
            if (input == null) throw new IOException("缺少数据库资源 " + name);
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 由调用者给出锁内工作，返回 true 表示本次新建或写入。 */
    private interface Work {
        /** @return 是否第一次写入 @throws SQLException SQL 失败 @throws IOException 重组失败 */
        boolean execute() throws SQLException, IOException;
    }

    /** @param work 需要原子提交的完整操作
     * @return 回调的业务结果，只有 commit 成功才交给控制台
     * @throws IOException 文件或领域内容错误
     * @throws SQLException 锁、写入或提交失败 */
    private boolean transaction(Work work) throws SQLException, IOException {
        if (!connection.getAutoCommit()) throw new SQLException("迁移需要独立的自动提交连接");
        connection.setAutoCommit(false);
        boolean changed;
        try {
            changed = work.execute();
            connection.commit();
        } catch (SQLException | IOException | RuntimeException failure) {
            try {
                connection.rollback();
                connection.setAutoCommit(true);
            } catch (SQLException rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            throw failure;
        }
        connection.setAutoCommit(true);
        return changed;
    }

    /** @return 是否新建项目 schema
     * @throws SQLException 已有同名非项目 schema 或建表失败
     * @throws IOException 建表资源缺失 */
    boolean initialize() throws SQLException, IOException {
        return transaction(() -> {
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
            }
            return true;
        });
    }

    /** @param lock 导入时锁住状态行，等待中的会话随后看到前一事务的提交
     * @return 是否已完整导入过（包括有效的空历史）
     * @throws SQLException 未初始化或关系模型版本不匹配 */
    private boolean state(boolean lock) throws SQLException {
        String query = "SELECT imported FROM migration_state WHERE singleton AND format_version=1";
        try (var statement = connection.prepareStatement(lock ? query + " FOR UPDATE" : query);
             var rows = statement.executeQuery()) {
            if (!rows.next()) throw new SQLException("项目迁移状态缺失或版本不匹配");
            return rows.getBoolean(1);
        }
    }

    /** @param input 从旧 JSON 严格读出的完整历史
     * @return 首次写入为 true，完全相同的重放为 false
     * @throws SQLException 数据库拒收字段、约束失败或目标冲突
     * @throws IOException 数据库回读不符合领域格式 */
    boolean importHistory(CandidateHistory input) throws SQLException, IOException {
        return transaction(() -> {
            boolean imported = state(true);
            var previous = read();
            if (imported) {
                if (same(input, previous)) return false;
                throw new SQLException("目标历史冲突：已导入不同内容");
            }
            if (!previous.equals(CandidateHistory.empty())) throw new SQLException("未标记导入的目标已有历史");
            new HistoryRows(connection).insert(input);
            var restored = read();
            if (!same(input, restored)) throw new IOException("逐字段核对失败：数据库无法原样表示输入历史");
            try (var update = connection.prepareStatement("UPDATE migration_state SET imported=true WHERE singleton")) {
                if (update.executeUpdate() != 1) throw new SQLException("迁移状态写入失败");
            }
            return true;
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
