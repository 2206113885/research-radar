/* 关系层验证：用真实写入记录、锁队列、断点和故障注入检查事务效果。 */
package researchradar;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** 每项使用独立 schema；观察连接从事务外读取已提交状态。 */
class PostgresIncrementIT extends PostgresTestSchema {
    /** 审计八张业务表，包含扫描不应触碰的旧档表。 */
    private static final List<String> TABLES = List.of("candidate_group", "source_evidence", "metadata_snapshot",
            "observation_period", "period_snapshot", "source_claim", "claim_identity", "legacy_record");

    /** 构造一个推荐组。原始链接的大写主机与转义拼写用于验证严格回读。 */
    private static CandidateGroups.Result batch(String id, String title) {
        var groups = new CandidateGroups();
        var row = new DatasetCandidate(DatasetCandidate.Channel.ZENODO, id, "10.9/" + id, List.of(title),
                List.of(), null, Instant.EPOCH, "", URI.create("https://EXAMPLE.org/%2f"), "", "", "", List.of());
        groups.add(List.of(new CandidateGroups.Observation(row, List.of(title))));
        return groups.result();
    }

    /** 固定纳秒可区分 PostgreSQL 常用的微秒时间精度。 */
    private static Clock clock(int second) {
        return Clock.fixed(Instant.ofEpochSecond(second, 987654321), ZoneOffset.UTC);
    }

    /** 构造与固定批次相配的运行上下文，让底层事务测试也通过正式的事件写入路径。 */
    private ScanRun run(Clock clock) {
        var run = new ScanRun(directory, "--scan-sources-db", clock);
        var coverage = new Pagination.Coverage("完整分页", "无下一页", 1, "1", "1/1");
        run.sources.replaceAll((label, old) -> new ScanRun.Source("成功", 1, 1, 0, 1, 1, coverage, null));
        return run;
    }

    /** 每次调用都经过生产仓库的新连接。 */
    private HistoryComparison save(String id, String title, int second) throws IOException {
        return new PostgresHistoryStore(env).save(batch(id, title), clock(second), run(clock(second)), DataCiteFixtures.WINDOW);
    }

    /** 通过测例专用连接执行固定 DDL 或事务外的准备语句。 */
    private void execute(String sql) throws SQLException {
        try (var statement = connection.createStatement()) { statement.execute(sql); }
    }

    /** @return 查询第一列的全部字符串，用于比较物理行键、事件或锁队列。 */
    private List<String> strings(String sql) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            var result = new ArrayList<String>();
            while (rows.next()) result.add(rows.getString(1));
            return result;
        }
    }

    /** 在旧库增加测试触发器，按事件顺序记录行写入及整表截断；这些对象仅存在于测试 schema。 */
    private void auditWrites() throws SQLException {
        execute("CREATE TABLE writes(seq bigint GENERATED ALWAYS AS IDENTITY, event text)");
        execute("""
                CREATE FUNCTION record_write() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                    INSERT INTO writes(event) VALUES (TG_OP || ' ' || TG_TABLE_NAME);
                    RETURN NULL;
                END $$""");
        for (String table : TABLES) {
            execute("CREATE TRIGGER log_row AFTER INSERT OR UPDATE OR DELETE ON " + table
                    + " FOR EACH ROW EXECUTE FUNCTION record_write()");
            execute("CREATE TRIGGER log_truncate AFTER TRUNCATE ON " + table
                    + " FOR EACH STATEMENT EXECUTE FUNCTION record_write()");
        }
    }

    /** 返回并消费上轮触发器事件，方便下一次只断言增量。 */
    private List<String> writes() throws SQLException {
        var events = strings("SELECT event FROM writes ORDER BY seq");
        execute("DELETE FROM writes");
        return events;
    }

    /** 用物理行版本、主键、行数及实际 SQL 事件区分原地更新、重新插入与无写入重放。 */
    @Test void auditsPhysicalWrites() throws Exception {
        database.importHistory(CandidateHistory.empty());
        auditWrites();
        save("a", "A", 1);
        assertEquals(List.of("INSERT candidate_group", "INSERT source_evidence", "INSERT metadata_snapshot",
                "INSERT observation_period", "INSERT period_snapshot", "INSERT source_claim", "INSERT claim_identity"), writes());
        var original = strings("SELECT g || '/' || s || '/' || n || '/' || xmin::text || '/' || metadata::text"
                + " FROM metadata_snapshot WHERE g=0 AND s=0 AND n=0");
        save("a", "A", 1);
        assertEquals(List.of(), writes());
        save("a", "A", 2);
        assertEquals(List.of("UPDATE observation_period"), writes());
        save("a", "B", 3);
        assertEquals(List.of("INSERT metadata_snapshot", "INSERT observation_period", "INSERT period_snapshot"), writes());
        save("a", "A", 4);
        assertEquals(List.of("INSERT observation_period", "INSERT period_snapshot"), writes());
        assertEquals(original, strings("SELECT g || '/' || s || '/' || n || '/' || xmin::text || '/' || metadata::text"
                + " FROM metadata_snapshot WHERE g=0 AND s=0 AND n=0"));
        var evidence = database.read().candidates().getFirst().sources().getFirst();
        assertEquals(clock(2).instant(), evidence.periods().getFirst().lastSeen());
        assertEquals(List.of("2/3/3"), strings("SELECT (SELECT count(*) FROM metadata_snapshot) || '/' ||"
                + " (SELECT count(*) FROM observation_period) || '/' || (SELECT count(*) FROM period_snapshot)"));
    }

    /** 固定样本逐层注入真实缺口。主键和外键随同移动，使关系约束全部成立。 */
    @ParameterizedTest @ValueSource(strings = {"g","s","n","p","c","k","l"})
    void rejectsGapsBeforeAppend(String position) throws Exception {
        database.importHistory(CandidateHistory.empty());
        // 有多个成员的层跳过内部位置，只有一条旧记录的层则从 1 开始。
        int start = position.equals("l") ? 0 : 1;
        execute("CREATE FUNCTION skip_slot() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                + "IF NEW." + position + ">=" + start + " THEN NEW." + position + "=NEW." + position
                + "+1; END IF; RETURN NEW; END $$");
        // 同一列名在所有子表中沿用同一父坐标，连外键一起平移，不关闭任何约束。
        for (var table : strings("SELECT table_name FROM information_schema.columns WHERE table_schema=current_schema()"
                + " AND column_name='" + position + "'")) {
            execute("CREATE TRIGGER hole BEFORE INSERT ON " + table + " FOR EACH ROW EXECUTE FUNCTION skip_slot()");
        }
        new HistoryRows(connection).append(CandidateHistory.empty(), new CandidateHistoryStore(file).load());
        auditWrites();
        assertTrue(assertThrows(IOException.class, database::read).getMessage().contains("." + position));
        assertTrue(assertThrows(IOException.class, () -> save("fresh", "新增", 1)).getMessage().contains("." + position));
        assertEquals(List.of(), writes());
    }

    /** 持锁者阻塞状态行；真实等待应在三秒预算附近结束，而非由测试线程取消。 */
    @Test void lockTimeoutKeepsHistory() throws Exception {
        database.importHistory(CandidateHistory.empty());
        save("a", "A", 1);
        connection.setAutoCommit(false);
        execute("SELECT * FROM migration_state FOR UPDATE");
        try {
            long start = System.nanoTime();
            var failure = assertThrows(IOException.class, () -> save("b", "B", 2));
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertEquals("55P03", ((SQLException) failure.getCause()).getSQLState());
            assertTrue(ms >= 2700 && ms < 8500, "锁等待毫秒 " + ms);
        } finally {
            connection.rollback();
            connection.setAutoCommit(true);
        }
        assertEquals(1, database.read().candidates().size());
        assertEquals(1, save("b", "B", 3).counts().added());
    }

    /** 两个会话分别使用实际事务实现，同时等待第三条连接的状态行，再验证双方提交结果。 */
    @ParameterizedTest @ValueSource(booleans = {false,true})
    void serializesWriters(boolean same) throws Exception {
        database.importHistory(CandidateHistory.empty());
        connection.setAutoCommit(false);
        execute("SELECT * FROM migration_state FOR UPDATE");
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> writer("a"));
            var b = pool.submit(() -> writer(same ? "a" : "b"));
            try (var observer = DatabaseCommand.connect(env); var check = observer.prepareStatement(
                    "SELECT count(*) FROM pg_stat_activity WHERE application_name=? AND wait_event_type='Lock'")) {
                check.setString(1, schema);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
                int waiting;
                do {
                    try (var rows = check.executeQuery()) { rows.next(); waiting = rows.getInt(1); }
                    if (waiting < 2) Thread.sleep(15);
                } while (waiting < 2 && System.nanoTime() < deadline);
                assertEquals(2, waiting);
            } finally {
                connection.commit();
                connection.setAutoCommit(true);
            }
            int added = a.get(6, TimeUnit.SECONDS).counts().added() + b.get(6, TimeUnit.SECONDS).counts().added();
            assertEquals(same ? 1 : 2, added);
            assertEquals(added, database.read().candidates().size());
        }
    }

    /** 给竞争者设置可查询的会话名，使用同一纳秒避免人为引入时钟倒序。 */
    private HistoryComparison writer(String id) throws Exception {
        try (var client = DatabaseCommand.connect(env); var statement = client.createStatement()) {
            statement.execute("SET application_name='" + schema + "'");
            return new HistoryDatabase(client, schema).save(batch(id, "A"), clock(1), run(clock(1)), DataCiteFixtures.WINDOW);
        }
    }

    /** 最后写声明时失败、链接仅改主机大小写、SQL 本身运行超时三种故障都须保护既有行。 */
    @ParameterizedTest @ValueSource(strings = {"写入","回读","执行超时"})
    void rollsBackAfterPartialWrite(String fault) throws Exception {
        database.importHistory(CandidateHistory.empty());
        save("a", "A", 1);
        var original = HistoryDatabase.JSON.valueToTree(database.read());
        boolean mismatch = fault.equals("回读");
        String action = switch (fault) {
            case "回读" -> "NEW.metadata=jsonb_set(NEW.metadata,'{landingPage}',to_jsonb('https://example.org/%2f'::text));";
            case "执行超时" -> "PERFORM pg_sleep(40);";
            default -> "RAISE EXCEPTION 'injected write failure';";
        };
        execute("CREATE FUNCTION fail_row() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN " + action + " RETURN NEW; END $$");
        execute("CREATE TRIGGER fail_row BEFORE INSERT ON " + (mismatch ? "metadata_snapshot" : "claim_identity")
                + " FOR EACH ROW EXECUTE FUNCTION fail_row()");
        long start = System.nanoTime();
        var failure = assertThrows(IOException.class, () -> save("b", "B", 2));
        if (mismatch) assertTrue(failure.getMessage().contains("逐字段核对失败"));
        else assertEquals(fault.equals("执行超时") ? "57014" : "P0001", ((SQLException) failure.getCause()).getSQLState());
        if (fault.equals("执行超时")) {
            long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue(ms >= 29000 && ms < 38000, "执行等待毫秒 " + ms);
        }
        assertEquals(original, HistoryDatabase.JSON.valueToTree(database.read()));
    }

    /** 新建库直接采用当前版本；运行事件写入出错或读回被改写都会撤销当轮候选增量。 */
    @ParameterizedTest @ValueSource(booleans = {false,true})
    void eventFailureRollsBackHistory(boolean rewrite) throws Exception {
        assertEquals(List.of(Integer.toString(HistoryDatabase.MODEL_VERSION)), strings("SELECT format_version FROM migration_state"));
        database.importHistory(CandidateHistory.empty());
        save("a", "首次", 1);
        var before = HistoryDatabase.JSON.valueToTree(database.read());
        execute("CREATE FUNCTION damage_event() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN " +
                (rewrite ? "NEW.markdown='已改写'; RETURN NEW;" : "RAISE EXCEPTION '事件写入故障';") + " END $$");
        execute("CREATE TRIGGER damage_event BEFORE INSERT ON scan_run FOR EACH ROW EXECUTE FUNCTION damage_event()");
        var failure = assertThrows(IOException.class, () -> save("b", "第二组", 2));
        assertTrue(failure.getMessage().contains(rewrite ? "回读不一致" : "事件写入故障"));
        assertEquals(before, HistoryDatabase.JSON.valueToTree(database.read()));
        assertEquals(List.of("1"), strings("SELECT count(*) FROM scan_run"));
    }

    /** 同一标识用于另一个输入，即使比较已经算出新增，唯一约束也使整轮回滚。 */
    @Test void conflictingRunIdCannotReplaceFirstResult() throws Exception {
        database.importHistory(CandidateHistory.empty());
        var store = new PostgresHistoryStore(env);
        var run = run(clock(1));
        store.save(batch("a","第一组"), clock(1), run, DataCiteFixtures.WINDOW);
        var before = HistoryDatabase.JSON.valueToTree(database.read());
        var original = database.runs().get(run.id);
        var failure = assertThrows(IOException.class, () ->
                store.save(batch("b","另一组"), clock(2), run, DataCiteFixtures.WINDOW));
        assertEquals("23505", ((SQLException) failure.getCause()).getSQLState());
        assertEquals(before, HistoryDatabase.JSON.valueToTree(database.read()));
        assertEquals(original, database.runs().get(run.id));
        assertThrows(SQLException.class, () -> execute("UPDATE scan_run SET markdown='改写'"));
        assertEquals(original, database.runs().get(run.id));
    }

    /** 让真实 COMMIT 生效后模拟确认丢失，另一连接证明服务器已经保存，日志必须表达不确定。 */
    @Test void distinguishesLostCommitAcknowledgement() throws Exception {
        database.importHistory(CandidateHistory.empty());
        try (var client = DatabaseCommand.connect(env)) {
            Connection lostReply = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                        try {
                            Object result = method.invoke(client, args);
                            if (method.getName().equals("commit")) throw new SQLException("确认丢失", "08006");
                            return result;
                        } catch (InvocationTargetException wrapped) { throw wrapped.getCause(); }
                    });
            var session = new HistoryDatabase(lostReply, schema);
            var run = run(clock(1));
            var failure = assertThrows(HistoryRepository.UnconfirmedCommit.class,
                    () -> session.save(batch("a", "A"), clock(1), run, DataCiteFixtures.WINDOW));
            assertEquals(1, database.read().candidates().size());
            var event = database.runs().get(run.id);
            assertEquals(1, event.event().at("/counts/added").intValue());
            assertTrue(event.markdown().contains(run.id));
            run.storageFailed(failure);
            assertEquals(1, run.finish(null, 1, System.out, System.err));
            var log = HistoryDatabase.JSON.readTree(directory.resolve("runs").resolve(run.id + ".json").toFile());
            assertEquals("提交结果不确定", log.path("historyStatus").asText());
            assertTrue(log.path("counts").isNull());
            assertEquals("未发布", log.path("reportStatus").asText());
        }
    }
}
