/* 迁移集成测试：Failsafe 专用入口，每项使用真实 PostgreSQL 连接、随机项目 schema 和临时文件。 */
package researchradar;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 使用项目实际 JDBC 仓库及 CLI，测试数据由固定 v2 样本产生。 */
class PostgresHistoryIT {
    /** 每项独有的源文件目录。 */
    @TempDir Path directory;
    /** 连接参数只来自显式测试库配置。 */
    private final Map<String, String> env = new HashMap<>(System.getenv());
    /** 每个用例只清理自己随机生成并成功创建的 schema。 */
    private final String schema = "research_radar_it_" + UUID.randomUUID().toString().replace("-", "");
    /** 独占会话负责初始化及检查持久状态。 */
    private Connection connection;
    /** 固定初始配置，负向测试可在独立副本里模拟错误用户或库名。 */
    private Map<String, String> cleanupEnv;
    /** 进入业务代码，与 CLI 共享读写、事务及约束。 */
    private HistoryDatabase database;
    /** setup 成功新建后才交给清理逻辑。 */
    private boolean owned;
    /** 临时 JSON 的精确位置。 */
    private Path file;
    /** 捕获命令诊断，以便断言失败来自预期阶段。 */
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();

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
        owned = database.initialize();
        assertTrue(owned);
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

    /** 使用独立连接运行完整命令，收集标准输出和诊断。 */
    private int run(String command) {
        output.reset();
        try (var stream = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            return DatabaseCommand.run(command, file, env, stream, stream);
        }
    }

    /** @return 当前复制文件严格解析后的输入对象 */
    private CandidateHistory history() throws Exception { return new CandidateHistoryStore(file).load(false); }

    /** 真实服务和驱动报告版本；不存在的随机数据库通过服务端返回连接失败。 */
    @Test void connectionAndFailure() {
        assertEquals(0, run("--db-check"));
        assertTrue(output.toString().contains("JDBC"));
        env.put("RADAR_DB_NAME", schema);
        assertEquals(1, run("--db-check"));
        assertTrue(output.toString().contains(schema));
    }

    /** 再次初始化应确认同一状态，保留已迁移内容。 */
    @Test void initializeTwice() throws Exception {
        assertTrue(database.importHistory(history()));
        assertFalse(database.initialize());
        assertEquals(history(), database.read());
    }

    /** 通过故意重复序号、业务键及跨来源引用，直接核实两种约束的 SQLSTATE。 */
    @Test void relationalConstraints() throws Exception {
        assertTrue(database.importHistory(history()));
        connection.setAutoCommit(true);
        try (var statement = connection.createStatement()) {
            for (String sql : List.of("INSERT INTO candidate_group SELECT * FROM candidate_group WHERE g=0",
                    "INSERT INTO candidate_group SELECT 99,identity FROM candidate_group WHERE g=0",
                    "INSERT INTO source_evidence SELECT g,99,channel,raw_id FROM source_evidence WHERE s=0")) {
                assertEquals("23505", assertThrows(SQLException.class, () -> statement.execute(sql)).getSQLState());
            }
            // 第 1 号快照在另一来源存在；本来源只有 0，单列外键会漏掉这种错误。
            assertEquals("23503", assertThrows(SQLException.class,
                    () -> statement.execute("INSERT INTO period_snapshot VALUES (0,1,0,1)")).getSQLState());
        }
    }

    /** 真实命令逐字段回读。核对原文、精度、纳秒、冲突、多个快照引用和输入字节。 */
    @Test void fullRoundTripAndAudit() throws Exception {
        var original = Files.readAllBytes(file);
        var legacy = directory.resolve("datasets.properties");
        Files.writeString(legacy, "保留旧档\n");
        var oldBytes = Files.readAllBytes(legacy);
        var expected = history();
        assertEquals(0, run("--db-import-history"), output::toString);
        assertTrue(output.toString().contains("多拼写键 1"));
        assertTrue(output.toString().contains("并存声明 1，多个 DOI 声明 1"));
        assertTrue(output.toString().contains("比较键 [10.2/Äa]，原始 ID"));
        var actual = database.read();
        assertEquals(expected, actual);
        assertEquals(HistoryDatabase.JSON.valueToTree(expected), HistoryDatabase.JSON.valueToTree(actual));
        var source = actual.candidates().getFirst().sources().getFirst();
        assertEquals(List.of(List.of(0), List.of(1), List.of(0), List.of(0, 1)),
                source.periods().stream().map(CandidateHistory.Period::snapshots).toList());
        assertEquals(1, source.periods().getFirst().firstSeen().getNano());
        assertEquals(999999999, source.snapshots().getFirst().created().getNano());
        assertEquals(0, run("--db-list"));
        assertTrue(output.toString().contains("原 DOI、平台创建、首次及最近发现时间未知"));
        assertArrayEquals(original, Files.readAllBytes(file));
        assertArrayEquals(oldBytes, Files.readAllBytes(legacy));
    }

    /** 重放完全相同的内容不会追加；即使 Java URI.equals 认为相同，链接原文改变也必须拒绝。 */
    @Test void replayAndConflict() throws Exception {
        var input = history();
        assertTrue(database.importHistory(input));
        assertFalse(database.importHistory(input));
        Files.writeString(file, Files.readString(file).replace("https://EXAMPLE.org", "https://example.org"));
        assertEquals(1, run("--db-import-history"));
        assertTrue(output.toString().contains("目标历史冲突"));
        assertEquals(HistoryDatabase.JSON.valueToTree(input), HistoryDatabase.JSON.valueToTree(database.read()));
    }

    /** 区分未迁移与已经迁移的空历史。 */
    @Test void importedEmptyIsProtected() throws Exception {
        var empty = CandidateHistory.empty();
        assertTrue(database.importHistory(empty));
        assertFalse(database.importHistory(empty));
        assertThrows(SQLException.class, () -> database.importHistory(history()));
        assertEquals(empty, database.read());
    }

    /** 最后一张表的文本含 PostgreSQL 拒收的 NUL。前面成功插入的所有行及状态都应回滚。 */
    @Test void rejectsUnrepresentableTextAtomically() throws Exception {
        var original = Files.readString(file);
        String invalid = original.replace("旧记录", "旧\\u0000记录");
        Files.writeString(file, invalid);
        assertTrue(history().legacy().getFirst().title().contains("\0"));
        assertEquals(1, run("--db-import-history"));
        assertTrue(output.toString().contains("0x00"), output::toString);
        assertEquals(invalid, Files.readString(file));
        assertEquals(CandidateHistory.empty(), database.read());
        Files.writeString(file, original);
        assertTrue(database.importHistory(history()));
    }

    /** 错误类型、未知字段、截断、丢失文件均在连接前报告。已提交的数据库内容可再次读取。 */
    @Test void rejectsDamagedSourceBeforeConnecting() throws Exception {
        var original = history();
        assertTrue(database.importHistory(original));
        env.remove("RADAR_DB_USER");
        for (String bad : List.of("{", "{\"schemaVersion\":2,\"extra\":9}",
                Files.readString(file).replace("\"schemaVersion\": 2", "\"unknown\": 9, \"schemaVersion\": 2"))) {
            Files.writeString(file, bad);
            assertEquals(1, run("--db-import-history"));
            assertTrue(output.toString().contains("候选历史格式错误"));
            assertEquals(bad, Files.readString(file));
        }
        Files.delete(file);
        assertEquals(1, run("--db-import-history"));
        assertTrue(output.toString().contains("history-v2.json"));
        assertEquals(original, database.read());
    }

    /** 已有命名空间如缺少项目格式标记，重复初始化必须失败，并保留原有表。 */
    @Test void refusesUnrecognizedSchema() throws Exception {
        try (var ddl = connection.createStatement()) {
            ddl.execute("ALTER TABLE migration_state RENAME TO unrelated_state");
            assertThrows(SQLException.class, database::initialize);
            try (var rows = ddl.executeQuery("SELECT imported FROM unrelated_state")) {
                assertTrue(rows.next());
                assertFalse(rows.getBoolean(1));
            }
        }
    }

    /** 测试专用触发器模拟入库时有字段被改变。普通 URI.equals 会放过主机大小写变化；
     * 逐字段原文比较必须阻止提交，状态应与真正的空库一致。 */
    @Test void roundTripMismatchRollsBack() throws Exception {
        try (var ddl = connection.createStatement()) {
            ddl.execute("""
                    CREATE FUNCTION change_link() RETURNS trigger LANGUAGE plpgsql AS $$
                    BEGIN
                        NEW.metadata = jsonb_set(NEW.metadata, '{landingPage}',
                            to_jsonb(replace(NEW.metadata->>'landingPage', 'EXAMPLE', 'example')));
                        RETURN NEW;
                    END $$""");
            ddl.execute("CREATE TRIGGER change_link BEFORE INSERT ON metadata_snapshot "
                    + "FOR EACH ROW EXECUTE FUNCTION change_link()");
            assertEquals(1, run("--db-import-history"));
            assertTrue(output.toString().contains("逐字段核对失败"), output::toString);
            assertEquals(CandidateHistory.empty(), database.read());
            ddl.execute("DROP TRIGGER change_link ON metadata_snapshot");
            assertTrue(database.importHistory(history()));
        }
    }

    /** 主会话持有状态行；两条独立 JDBC 会话同时竞争，数据库报告两者均在等锁后才放行。 */
    @Test void concurrentImportsSerialize() throws Exception {
        var input = history();
        connection.setAutoCommit(false);
        try (var held = connection.createStatement()) {
            held.execute("SELECT * FROM migration_state FOR UPDATE");
        }
        var ready = new CountDownLatch(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> writer = () -> {
                try (var client = DatabaseCommand.connect(env); var statement = client.createStatement()) {
                    statement.execute("SET lock_timeout = '15s'");
                    statement.execute("SET application_name = '" + schema + "'");
                    var store = new HistoryDatabase(client, schema);
                    ready.countDown();
                    return store.importHistory(input);
                }
            };
            var first = pool.submit(writer);
            var second = pool.submit(writer);
            try (var observer = DatabaseCommand.connect(env); var check = observer.prepareStatement(
                    "SELECT count(*) FROM pg_stat_activity WHERE application_name=? AND wait_event_type='Lock'")) {
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                check.setString(1, schema);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                int waiting;
                do {
                    try (var rows = check.executeQuery()) {
                        rows.next();
                        waiting = rows.getInt(1);
                    }
                    if (waiting < 2) Thread.sleep(20);
                } while (waiting < 2 && System.nanoTime() < deadline);
                assertEquals(2, waiting);
            } finally {
                connection.commit();
            }
            assertNotEquals(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        }
        assertEquals(input, database.read());
    }
}
