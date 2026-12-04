/* JDBC 测试环境：旧迁移和正式扫描用例共用独立库及逐例清理。 */
package researchradar;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 仅在显式 PostgreSQL profile 中，由具体用例继承的真实数据库环境。 */
abstract class PostgresTestSchema {
    /** 每项独有的源文件目录。 */
    @TempDir Path directory;
    /** 连接参数只来自显式测试库配置。 */
    final Map<String, String> env = new HashMap<>(System.getenv());
    /** 每个用例只清理自己随机生成并成功创建的 schema。 */
    final String schema = "research_radar_it_" + UUID.randomUUID().toString().replace("-", "");
    /** 独占会话负责初始化及检查持久状态。 */
    Connection connection;
    /** 固定初始配置，负向测试可在独立副本里模拟错误用户或库名。 */
    private Map<String, String> cleanupEnv;
    /** 进入业务代码，与 CLI 共享读写、事务及约束。 */
    HistoryDatabase database;
    /** setup 成功新建后才交给清理逻辑。 */
    private boolean owned;
    /** 临时 JSON 的精确位置。 */
    Path file;
    /** 复制带纳秒、冲突、旧档与回退时期的固定 JSON，打开独立测试库。 */
    @BeforeEach void prepare() throws Exception {
        String testName = env.get("RADAR_TEST_DB_NAME");
        assertNotNull(testName, "postgres profile 需要显式 RADAR_TEST_DB_NAME");
        assertNotEquals(env.get("RADAR_DB_NAME"), testName, "测试库必须独立");
        env.put("RADAR_DB_NAME", testName);
        env.put("RADAR_DB_SCHEMA", schema);
        file = directory.resolve("history-v2.json");
        try (var input = getClass().getResourceAsStream("/researchradar/db/history-v2.json")) {
            assertNotNull(input);
            Files.copy(input, file);
        }
        cleanupEnv = Map.copyOf(env);
        connection = DatabaseCommand.connect(env);
        database = new HistoryDatabase(connection, schema);
        owned = initializeSchema();
        assertTrue(owned);
    }

    /** 普通测试从新版空库开始。升级测试覆写此步以载入上一版实际 DDL。 */
    boolean initializeSchema() throws Exception { return database.initialize(); }

    /** 只在随机测试 schema 中移除新增表，旧模型迁移样例从它们的实际表集合开始。 */
    void dropKnowledge() throws java.sql.SQLException {
        try (var sql=connection.createStatement()) {
            sql.execute("DROP TABLE kb_note,kb_status_event,kb_opportunity,kb_project_target,kb_project,"
                    +"kb_favorite_tag,kb_tag,kb_favorite,kb_target");
        }
    }

    /** 关闭测试会话，只删除本用例新建的随机命名空间。 */
    @AfterEach void clean() throws Exception {
        if (connection != null) connection.close();
        if (owned) {
            try (var cleanup = DatabaseCommand.connect(cleanupEnv); var ddl = cleanup.createStatement()) {
                ddl.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }
}
