/* JDBC 查询适配器：每个请求独占一个只读连接，列表和计数共用同一 PostgreSQL 快照。 */
package researchradar;

import com.fasterxml.jackson.core.type.TypeReference;
import java.io.IOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;

/** 只提供查阅方法；连接、项目命名空间及模型 2 校验沿用 CLI 的 JDBC 实现。 */
final class WebRepository {
    /** 事件、身份和历史快照跨 JSON 边界后仅保留普通 Map/List/标量。 */
    static final TypeReference<Map<String, Object>> OBJECT = new TypeReference<>() {};
    /** 启动时的环境，只传给既有连接器，不进入响应或日志。 */
    private final Map<String, String> environment;
    /** 独立 SQL 资源只在组装 Bean 时读取一次。 */
    private final String candidatePage;

    /** @param environment 本机 JDBC 配置，测试可提供隔离副本 */
    WebRepository(Map<String, String> environment) {
        this.environment = Map.copyOf(environment);
        try {
            candidatePage = HistoryDatabase.sql("candidate-page.sql");
        } catch (IOException missing) {
            throw new IllegalStateException("缺少候选摘要查询资源", missing);
        }
    }

    /** 在已经检查过版本和导入标记的同一事务内执行一次查询。 */
    private interface Query<T> {
        /** @param connection 已开始只读事务的连接 @param db 已绑定的历史读取器 @return 查询值 */
        T read(Connection connection, HistoryDatabase db) throws SQLException, IOException;
    }

    /** @param query 请求所需的查询 @return 全部读取成功后的结果
     * @throws SQLException 依赖不可用或格式不符 @throws IOException 存档未通过原有校验 */
    private <T> T read(Query<T> query) throws SQLException, IOException {
        try (var connection = DatabaseCommand.connect(environment)) {
            connection.setReadOnly(true);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setAutoCommit(false);
            var db = new HistoryDatabase(connection, environment.getOrDefault("RADAR_DB_SCHEMA", "research_radar"));
            try (var settings = connection.createStatement()) {
                settings.execute("SET LOCAL statement_timeout = '30s'");
            }
            db.requireImported();
            var result = query.read(connection, db);
            connection.commit();
            return result;
        } catch (IllegalArgumentException invalid) {
            throw new SQLException("项目配置或存储格式不可用", "08001", invalid);
        }
    }

    /** 核对就绪所需的历史表、事件表、列和读取权限。LIMIT 0 让探针在空库也可执行。
     * @return 就绪值 @throws SQLException 连接、权限或结构异常 @throws IOException 读取失败 */
    WebDto.Health health() throws SQLException, IOException {
        return read((connection, db) -> {
            try (var statement = connection.createStatement()) {
                statement.executeQuery("""
                    SELECT g.g,g.identity,s.g,s.s,s.channel,s.raw_id,m.g,m.s,m.n,m.metadata,
                           p.g,p.s,p.p,p.first_sec,p.first_nano,p.last_sec,p.last_nano,
                           r.g,r.s,r.p,r.n,c.c,c.channel,c.raw_id,i.c,i.k,i.identity,
                           l.l,l.source,l.id,l.title,l.description,l.publication_date,l.link,
                           e.run_id,e.event,e.markdown,e.published
                    FROM candidate_group g,source_evidence s,metadata_snapshot m,observation_period p,
                         period_snapshot r,source_claim c,claim_identity i,legacy_record l,scan_run e LIMIT 0
                    """).close();
            }
            return new WebDto.Health("UP", "READY");
        });
    }

    /** @return 原严格读取器核验后的完整历史；首版详情复用其位置与跨组约束 */
    CandidateHistory history() throws SQLException, IOException {
        return read((connection, db) -> db.read());
    }

    /** 按当前位置读取一条投影；泛型使两类列表共用分页事务。 */
    private interface Row<T> {
        /** @param rows 已定位的一行 @return Web 摘要 */
        T map(ResultSet rows) throws SQLException, IOException;
    }

    /** @param countSql 固定的计数 SQL @param sql 带排序、容量和偏移参数的 SQL
     * @param page 零基页号 @param size 容量 @param row 投影函数 @return 同一可见版本的总数及页内容 */
    private <T> WebDto.Page<T> page(String countSql, String sql, int page, int size, Row<T> row)
            throws SQLException, IOException {
        return read((connection, db) -> {
            long total;
            try (var counter = connection.createStatement(); var count = counter.executeQuery(countSql)) {
                count.next();
                total = count.getLong(1);
            }
            var items = new ArrayList<T>();
            try (var statement = connection.prepareStatement(sql)) {
                statement.setInt(1, size);
                statement.setLong(2, (long) page * size);
                try (var rows = statement.executeQuery()) {
                    while (rows.next()) items.add(row.map(rows));
                }
            }
            return new WebDto.Page<>(page, size, total, items);
        });
    }

    /** @param page 零基页号 @param size 容量 @return 按追加位置排列的候选，观察时间保留纳秒 */
    WebDto.Page<WebDto.Candidate> candidates(int page, int size) throws SQLException, IOException {
        return page("SELECT count(*) FROM candidate_group", candidatePage, page, size, rows -> {
            if (rows.getString(2) == null || rows.getString(3) == null || rows.getObject(5) == null)
                throw new IOException("候选摘要缺少必要的快照或观察时期");
            return new WebDto.Candidate(rows.getInt(1), rows.getString(2), rows.getString(3), rows.getLong(4),
                    Instant.ofEpochSecond(rows.getLong(5), rows.getInt(6)).toString(),
                    Instant.ofEpochSecond(rows.getLong(7), rows.getInt(8)).toString());
        });
    }

    /** @param page 零基页号 @param size 容量 @return 按原始 Run ID 排序的发布状态 */
    WebDto.Page<WebDto.Run> runs(int page, int size) throws SQLException, IOException {
        return page("SELECT count(*) FROM scan_run",
                "SELECT run_id,published FROM scan_run ORDER BY run_id LIMIT ? OFFSET ?", page, size,
                rows -> new WebDto.Run(rows.getString(1), rows.getBoolean(2)));
    }

    /** @param id 原始 Run ID @return 该事件的精确 JSON 值，省略 Markdown 正文；缺行返回空 */
    Optional<WebDto.RunDetail> run(String id) throws SQLException, IOException {
        return read((connection, db) -> {
            try (var statement = connection.prepareStatement("SELECT published,event FROM scan_run WHERE run_id=?")) {
                statement.setString(1, id);
                try (var rows = statement.executeQuery()) {
                    if (!rows.next()) return Optional.empty();
                    var event = HistoryDatabase.JSON.readValue(rows.getString(2), OBJECT);
                    return Optional.of(new WebDto.RunDetail(id, rows.getBoolean(1), event));
                }
            }
        });
    }
}
