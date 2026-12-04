/* 版本迁移回归：以 V0.2.1 的实际建表脚本建立独立的旧库，观察成功与失败后的状态。 */
package researchradar;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** 保留真实旧约束及八张业务表。各例独享随机 schema。 */
class PostgresUpgradeIT extends PostgresTestSchema {
    /** 父类已设置 JDBC search_path；在一次事务中创建旧结构。 */
    @Override boolean initializeSchema() throws Exception {
        try (var script = getClass().getResourceAsStream("/researchradar/db/schema-v1.sql");
             var ddl = connection.createStatement()) {
            connection.setAutoCommit(false);
            ddl.execute("CREATE SCHEMA " + schema);
            ddl.execute(new String(script.readAllBytes(), StandardCharsets.UTF_8));
            connection.commit();
            connection.setAutoCommit(true);
            return true;
        }
    }

    /** @param sql 测试中固定的标量查询 @return 第一列的值 */
    private String scalar(String sql) throws SQLException {
        try (var query = connection.createStatement(); var rows = query.executeQuery(sql)) {
            assertTrue(rows.next());
            return rows.getString(1);
        }
    }

    /** 检验明确升级、重复执行、旧写者的版本条件，以及有无 imported 标记的两种状态。 */
    @ParameterizedTest @ValueSource(booleans = {false,true})
    void preservesEveryFieldAndImportFlag(boolean imported) throws Exception {
        var expected = imported ? new CandidateHistoryStore(file).load() : CandidateHistory.empty();
        if (imported) {
            new HistoryRows(connection).append(CandidateHistory.empty(), expected);
            try (var ddl = connection.createStatement()) { ddl.execute("UPDATE migration_state SET imported=true"); }
        }
        assertTrue(assertThrows(SQLException.class, database::read).getMessage().contains("--db-upgrade"));
        assertTrue(database.upgrade());
        assertFalse(database.upgrade());
        assertEquals(HistoryDatabase.JSON.valueToTree(expected), HistoryDatabase.JSON.valueToTree(database.read()));
        assertEquals(HistoryDatabase.MODEL_VERSION + "/" + imported, scalar("SELECT format_version || '/' || imported FROM migration_state"));
        assertEquals("0", scalar("SELECT count(*) FROM migration_state WHERE singleton AND format_version=1"));
        assertEquals("0", scalar("SELECT count(*) FROM scan_run"));
    }

    /** 在事件表创建后制造函数重名，验证同一事务中的版本号、约束及 DDL 全部回滚。 */
    @Test void rollsBackPartiallyExecutedUpgrade() throws Exception {
        var history = new CandidateHistoryStore(file).load();
        new HistoryRows(connection).append(CandidateHistory.empty(), history);
        try (var ddl = connection.createStatement()) {
            ddl.execute("UPDATE migration_state SET imported=true");
            ddl.execute("CREATE FUNCTION protect_scan_run() RETURNS integer LANGUAGE sql AS 'SELECT 7'");
            assertThrows(SQLException.class, database::upgrade);
            assertEquals("1/true", scalar("SELECT format_version || '/' || imported FROM migration_state"));
            assertNull(scalar("SELECT to_regclass('scan_run')"));
            assertEquals("23514", assertThrows(SQLException.class,
                    () -> ddl.execute("UPDATE migration_state SET format_version=2")).getSQLState());
            assertEquals("7", scalar("SELECT protect_scan_run()"));
            ddl.execute("DROP FUNCTION protect_scan_run()");
            assertTrue(database.upgrade());
            assertEquals(HistoryDatabase.JSON.valueToTree(history), HistoryDatabase.JSON.valueToTree(database.read()));
        }
    }

    /** 未知版本必须保留原值，也不能因升级而被认作版本 2。 */
    @Test void rejectsUnknownVersion() throws Exception {
        try (var ddl = connection.createStatement()) {
            ddl.execute("ALTER TABLE migration_state DROP CONSTRAINT migration_state_format_version_check");
            ddl.execute("UPDATE migration_state SET format_version=10");
            assertThrows(SQLException.class, database::upgrade);
            assertThrows(SQLException.class, database::runs);
            assertEquals("10", scalar("SELECT format_version FROM migration_state"));
        }
    }
}
