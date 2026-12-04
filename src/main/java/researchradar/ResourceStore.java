/* 科研资源的模型 6 仓库。查询由 PostgreSQL 排序分页，采集结束后才开启写事务。 */
package researchradar;

import java.io.IOException;
import java.sql.*;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.core.type.TypeReference;

/** 管理资源身份、观察与事件。每个来源运行使用独立事务，旧模块的表不参与写入。 */
final class ResourceStore {
    /** 一个进程的固定数据库连接环境；每次读写另开会话。 */
    private final Map<String,String> env;
    /** 只保留 JDBC 配置；业务仓库不持有平台令牌。 */
    ResourceStore(Map<String,String> environment) {
        var db = new HashMap<String,String>();
        environment.forEach((k,v) -> { if (k.startsWith("RADAR_DB_")) db.put(k,v); });
        env = Map.copyOf(db);
    }

    /** 建立独立事务并核对版本；列表计数和分页共用同一个可重复读快照。 */
    private Connection open(boolean read) throws SQLException {
        var c = DatabaseCommand.connect(env);
        try {
            c.setReadOnly(read);
            if (read) c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            new HistoryDatabase(c, env.getOrDefault("RADAR_DB_SCHEMA","research_radar"));
            try (var sql = c.createStatement()) {
                sql.execute("SET LOCAL lock_timeout='3s'");
                sql.execute("SET LOCAL statement_timeout='30s'");
                try (var r = sql.executeQuery("SELECT format_version FROM migration_state WHERE singleton")) {
                    if (!r.next() || r.getInt(1) < 6 || r.getInt(1) > HistoryDatabase.MODEL_VERSION) throw new SQLException("科研资源需要显式升级到模型 6","P0045");
                }
            }
            return c;
        } catch (SQLException | RuntimeException failure) { c.close(); throw failure; }
    }

    /** 开始网络请求前检查数据库，避免未升级时消耗平台预算。 */
    void ready() throws SQLException { open(true).close(); }

    /** CLI 与异步任务共享此入口。每轮只固定一次窗口并保存一次事件。 */
    ResourceScanner.Run scan(ResourceScanner scanner, Clock clock, UUID id) throws SQLException, IOException {
        ready();
        var started = clock.instant();
        var run = scanner.collect(id, new ScanWindow(started), started);
        save(run, clock);
        return run;
    }

    /** 同来源的比较在事务锁内依提交次序进行。JDBC 连接关闭会回滚任何未提交工作。 */
    void save(ResourceScanner.Run run, Clock clock) throws SQLException, IOException {
        boolean committed = false;
        try (var c = open(false)) {
            try (var lock = c.prepareStatement("SELECT pg_advisory_xact_lock(hashtext(current_schema()),hashtext(?))")) {
                lock.setString(1,run.source.name());
                lock.execute();
            }
            try (var insert = c.prepareStatement("INSERT INTO resource_run VALUES (?,?,?,'{}')")) {
                insert.setObject(1,run.id);
                insert.setString(2,run.source.name());
                insert.setTimestamp(3,Timestamp.from(run.started));
                insert.executeUpdate();
            }
            var seen = Timestamp.from(clock.instant());
            for (var hit : run.hits.values()) observe(c, run, hit, seen);
            try (var finish = c.prepareStatement("UPDATE resource_run SET evidence=?::jsonb WHERE id=?")) {
                finish.setString(1,HistoryDatabase.JSON.writeValueAsString(run));
                finish.setObject(2,run.id);
                finish.executeUpdate();
            }
            ScanCommit.confirm(c);
            committed = true;
        } catch (SQLException failure) {
            // 已明确收到提交确认时，连接清理失败不改变业务结果。
            if (!committed) throw failure;
        }
    }

    /** 将新快照与同一业务身份的上次观察比较。一轮内重复出现只追加一次观察。 */
    private static void observe(Connection c, ResourceScanner.Run run, ResourceScanner.Hit hit, Timestamp seen)
            throws SQLException, IOException {
        var record = hit.record();
        String snapshot = HistoryDatabase.JSON.writeValueAsString(record);
        JsonNode old = null;
        try (var find = c.prepareStatement("SELECT latest FROM resource_identity WHERE source=? AND stable_id=?")) {
            find.setString(1,run.source.name());
            find.setString(2,record.stableId());
            try (var rows = find.executeQuery()) {
                if (rows.next()) old = HistoryDatabase.JSON.readTree(rows.getString(1));
            }
        }
        var changes = changes(old, HistoryDatabase.JSON.valueToTree(record));
        if (old == null) run.fresh++;
        else if (changes.contains("历史重复")) run.known++;
        else run.changed++;
        long id;
        try (var upsert = c.prepareStatement("""
                INSERT INTO resource_identity(source,stable_id,first_seen,last_seen,latest) VALUES(?,?,?,?,?::jsonb)
                ON CONFLICT(source,stable_id) DO UPDATE SET last_seen=greatest(resource_identity.last_seen,excluded.last_seen),
                latest=excluded.latest RETURNING id
                """)) {
            upsert.setString(1,run.source.name());
            upsert.setString(2,record.stableId());
            upsert.setTimestamp(3,seen);
            upsert.setTimestamp(4,seen);
            upsert.setString(5,snapshot);
            try (var rows = upsert.executeQuery()) { rows.next(); id = rows.getLong(1); }
        }
        run.items.add(new ScanConsole.Item(record.stableId(), record.path(),
                old == null ? "新增" : changes.contains("历史重复") ? "重复" : "变化", "/resources/" + id));
        try (var insert = c.prepareStatement("""
                INSERT INTO resource_observation(resource_id,run_id,seen,snapshot,matches,changes)
                VALUES (?,?,?,?::jsonb,?::jsonb,?::jsonb)
                """)) {
            insert.setLong(1,id);
            insert.setObject(2,run.id);
            insert.setTimestamp(3,seen);
            insert.setString(4,snapshot);
            insert.setString(5,HistoryDatabase.JSON.writeValueAsString(hit.matches()));
            insert.setString(6,HistoryDatabase.JSON.writeValueAsString(changes));
            insert.executeUpdate();
        }
    }

    /** 路径、提交、推送与字段变化可以共存。仅在两个 SHA 均已知时判断提交变化。 */
    static List<String> changes(JsonNode old, JsonNode current) {
        if (old == null) return List.of("首次发现");
        if (old.equals(current)) return List.of("历史重复");
        var changes = new ArrayList<String>();
        if (!old.path("path").equals(current.path("path"))) changes.add("仓库路径变化");
        var before = old.path("fields");
        var after = current.path("fields");
        if (before.hasNonNull("sha") && after.hasNonNull("sha") && !before.get("sha").equals(after.get("sha")))
            changes.add("提交 SHA 变化（数据内容待核实）");
        if (before.hasNonNull("pushed_at") && !before.path("pushed_at").equals(after.path("pushed_at")))
            changes.add("推送时间变化（数据内容待核实）");
        after.fieldNames().forEachRemaining(key -> {
            if (!after.path(key).equals(before.path(key))) changes.add("元数据变化 · " + key);
        });
        before.fieldNames().forEachRemaining(key -> { if (!after.has(key)) changes.add("字段缺失 · " + key); });
        return changes;
    }

    /** 只将解析出的普通 JSON 类型交给 Jackson 3，避免双 Jackson 版本的树模型混用。 */
    private static Map<String,Object> object(String json) throws IOException {
        return HistoryDatabase.JSON.readValue(json,new TypeReference<Map<String,Object>>() {});
    }

    /** 数据库列表只返回轻量摘要，卡片原文由详情请求获取。 */
    record Item(long id, String source, String path, String description, String created, String modified,
                Instant firstSeen, Instant lastSeen) {}
    /** total 是同一筛选快照的匹配总数，items 只是请求页。 */
    record Page(long total, List<Item> items) {}

    /** 来源与字面文本使用绑定参数，排序只选择内部受限字段。 */
    Page list(String source, String text, boolean created, int page, int size) throws SQLException {
        String where = """
                 FROM resource_identity WHERE (?='' OR source=?) AND
                 (strpos(lower(latest->>'path'),lower(?))>0 OR strpos(lower(coalesce(latest->'fields'->>'description','')),lower(?))>0
                 OR EXISTS (SELECT 1 FROM jsonb_array_elements_text(coalesce(nullif(latest->'fields'->'tags','null'),
                   nullif(latest->'fields'->'topics','null'),'[]')) tag WHERE strpos(lower(tag),lower(?))>0))
                """;
        String sort = created ? "created" : "modified";
        try (var c = open(true); var count = c.prepareStatement("SELECT count(*)" + where);
             var rows = c.prepareStatement("SELECT id,source,latest->>'path',latest->'fields'->>'description',latest->>'created',"
                     + "latest->>'modified',first_seen,last_seen" + where + "ORDER BY (latest->>'" + sort
                     + "')::timestamptz DESC,id LIMIT ? OFFSET ?")) {
            for (var query : List.of(count,rows)) {
                query.setString(1,source);
                query.setString(2,source);
                for (int i = 3; i <= 5; i++) query.setString(i,text);
            }
            rows.setInt(6,size);
            rows.setLong(7,(long) page * size);
            long total;
            try (var r = count.executeQuery()) { r.next(); total = r.getLong(1); }
            var items = new ArrayList<Item>();
            try (var r = rows.executeQuery()) {
                while (r.next()) items.add(new Item(r.getLong(1),r.getString(2),r.getString(3),r.getString(4),
                        r.getString(5),r.getString(6),r.getTimestamp(7).toInstant(),r.getTimestamp(8).toInstant()));
            }
            return new Page(total,List.copyOf(items));
        }
    }

    /** 返回指定身份的当前快照及按观察顺序分页的历史，包括当时的卡片和查询证据。 */
    Map<String,Object> detail(long id, int page) throws SQLException, IOException { return detail(id,page,null); }

    /** 固定观察用仓库与观察编号共同定位，长期链接不受第一页内容变动影响。 */
    Map<String,Object> detail(long id,int page,Long observation) throws SQLException,IOException {
        try (var c = open(true); var query = c.prepareStatement("SELECT source,latest,first_seen,last_seen FROM resource_identity WHERE id=?");
             var history = c.prepareStatement("""
                     SELECT jsonb_build_object('seq',seq::text,'runId',run_id,'seen',seen,'snapshot',snapshot,'matches',matches,'changes',changes)
                     FROM resource_observation WHERE resource_id=? AND (?::bigint IS NULL OR seq=?) ORDER BY seq DESC LIMIT 11 OFFSET ?
                     """)) {
            query.setLong(1,id);
            var result = new LinkedHashMap<String,Object>();
            try (var r = query.executeQuery()) {
                if (!r.next()) throw new NoSuchElementException();
                result.put("source",r.getString(1));
                result.put("latest",object(r.getString(2)));
                result.put("firstSeen",r.getTimestamp(3).toInstant());
                result.put("lastSeen",r.getTimestamp(4).toInstant());
            }
            history.setLong(1,id);
            history.setObject(2,observation);
            history.setObject(3,observation);
            history.setLong(4,observation==null?(long) page * 10:0);
            var items = new ArrayList<Map<String,Object>>();
            try (var r = history.executeQuery()) { while (r.next()) items.add(object(r.getString(1))); }
            if (observation!=null && items.isEmpty()) throw new NoSuchElementException();
            result.put("hasNext",items.size() > 10);
            result.put("history",items.subList(0,Math.min(10,items.size())));
            return result;
        }
    }

    /** 最近二十次运行包括失败和零结果，跨进程重启可读。 */
    List<Map<String,Object>> recent() throws SQLException, IOException {
        try (var c = open(true); var q = c.createStatement();
             var r = q.executeQuery("SELECT evidence FROM resource_run ORDER BY started DESC,id LIMIT 20")) {
            var runs = new ArrayList<Map<String,Object>>();
            while (r.next()) runs.add(object(r.getString(1)));
            return runs;
        }
    }
}
