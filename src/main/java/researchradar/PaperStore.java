/* 论文仓库。所有写入在采集结束后短事务完成；查询在数据库中选出最高已见版本。 */
package researchradar;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 操作关系模型 3 至 10 的论文表，连接按操作取得并关闭。 */
final class PaperStore {
    /** 来自进程的固定数据库环境，绝不接受浏览器指定目标。 */
    private final Map<String, String> env;
    /** @param env 运行进程的本机连接参数，复制后不能由请求更换。 */
    PaperStore(Map<String, String> env) { this.env = Map.copyOf(env); }

    /** 配置项目命名空间和事务时限，模型 1/2 需要显式升级才能使用论文模块。 */
    void prepare(Connection c, boolean readOnly) throws SQLException {
        c.setReadOnly(readOnly);
        if (readOnly) c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
        c.setAutoCommit(false);
        new HistoryDatabase(c, env.getOrDefault("RADAR_DB_SCHEMA", "research_radar"));
        try (var s = c.createStatement()) {
            s.execute("SET LOCAL lock_timeout='3s'");
            s.execute("SET LOCAL statement_timeout='30s'");
            try (var r = s.executeQuery("SELECT 1 FROM migration_state WHERE singleton AND format_version BETWEEN 3 AND "
                    + HistoryDatabase.MODEL_VERSION)) {
                if (!r.next()) throw new SQLException("论文雷达需要关系模型 3，请先备份并显式升级", "P0042");
            }
        }
    }

    /** 网络前探测，不以启动或查看页面为契机创建任何结构。 */
    void ready() throws SQLException {
        try (var c = DatabaseCommand.connect(env)) { prepare(c, true); }
    }

    /** 组织完整运行。失败事件在独立事务中写入，已收部分论文不会进入历史。 */
    ArxivScan.Evidence scan(ArxivScan source, Clock clock, UUID id) throws SQLException, IOException {
        ready();
        var started = clock.instant();
        var window = new ScanWindow(started);
        var evidence = new ArxivScan.Evidence(id, window, started);
        return scan(source, clock, window, evidence, null);
    }

    /** 统一入口使用固定词表；旧入口仍在同一个失败事件边界内加载配置。 */
    ArxivScan.Evidence scan(ArxivScan source, Clock clock, ScanWindow window, ArxivScan.Evidence evidence,
                            List<String> words) throws SQLException, IOException {
        List<ArxivPaper> papers;
        try {
            papers = words == null ? source.collect(window, evidence) : source.collect(window, evidence, words);
        } catch (IOException failure) {
            evidence.outcome = "采集失败";
            evidence.reason = "覆盖未完成：" + failure.getMessage();
            papers = List.of();
        }
        save(papers, evidence, clock);
        return evidence;
    }

    /** @param papers 已完整复核的版本 @param evidence 本轮独有的统计 @param clock 本机观察时钟
     * 论文身份、版本与运行证据共用一次提交；异常时关闭连接回滚。 */
    void save(List<ArxivPaper> papers, ArxivScan.Evidence evidence, Clock clock) throws SQLException, IOException {
        boolean committed = false;
        try (var c = DatabaseCommand.connect(env)) {
            prepare(c, false);
            try (var s = c.createStatement()) {
                // 只串行化论文写者，数据集状态行不参与论文网络请求或比较。
                s.execute("LOCK TABLE paper IN SHARE ROW EXCLUSIVE MODE");
            }
            var now = Timestamp.from(clock.instant());
            try (var insert = c.prepareStatement("INSERT INTO paper VALUES (?,?,?) ON CONFLICT DO NOTHING");
                 var touch = c.prepareStatement("UPDATE paper SET last_seen=greatest(last_seen,?) WHERE base_id=?");
                 var highest = c.prepareStatement("SELECT coalesce(max(version),0) FROM paper_version WHERE base_id=?");
                 var version = c.prepareStatement("INSERT INTO paper_version VALUES (?,?,?::jsonb) ON CONFLICT DO NOTHING");
                 var refresh = c.prepareStatement("UPDATE paper_version SET metadata=?::jsonb WHERE base_id=? AND version=? AND metadata IS DISTINCT FROM ?::jsonb")) {
                // 一轮中同一基础编号只分类一次；若同时见到旧版和未见版本，归入版本变化。
                var fresh = new HashSet<String>();
                var changed = new HashSet<String>();
                var observed = new LinkedHashMap<String,List<Integer>>();
                // 记录写入本轮任何版本前的最高号，分类不受同批 v2/v3 到达顺序影响。
                var baseline = new LinkedHashMap<String,Integer>();
                for (var p : papers) {
                    if (!baseline.containsKey(p.baseId())) {
                        highest.setString(1, p.baseId());
                        try (var row = highest.executeQuery()) {
                            row.next();
                            baseline.put(p.baseId(), row.getInt(1));
                        }
                    }
                    observed.computeIfAbsent(p.baseId(), key -> new ArrayList<>()).add(p.version());
                    insert.setString(1, p.baseId());
                    insert.setTimestamp(2, now);
                    insert.setTimestamp(3, now);
                    if (insert.executeUpdate() == 1) fresh.add(p.baseId());
                    else {
                        touch.setTimestamp(1, now);
                        touch.setString(2, p.baseId());
                        touch.executeUpdate();
                    }
                    String json = HistoryDatabase.JSON.writeValueAsString(p);
                    version.setString(1, p.baseId());
                    version.setInt(2, p.version());
                    version.setString(3, json);
                    String observation;
                    if (version.executeUpdate() == 1) {
                        if (fresh.contains(p.baseId())) observation = "首次发现";
                        else {
                            changed.add(p.baseId());
                            observation = p.version() > baseline.get(p.baseId()) ? "新发现更高版本" : "补录较低历史版本";
                        }
                    } else {
                        // 同版本也可能后补 DOI 或出版信息，保留其最新返回值。
                        refresh.setString(1, json);
                        refresh.setString(2, p.baseId());
                        refresh.setInt(3, p.version());
                        refresh.setString(4, json);
                        observation = refresh.executeUpdate() == 0 ? "同版本重复确认" : "同版本元数据更新";
                    }
                    evidence.versionObservations.add(new ArxivScan.VersionObservation(p.baseId(), p.version(), observation));
                }
                evidence.fresh = fresh.size();
                evidence.changed = changed.size();
                evidence.known = observed.size() - fresh.size() - changed.size();
                observed.forEach((id, versions) -> {
                    String kind = fresh.contains(id) ? "首次发现" : changed.contains(id) ? "版本变化" : "已知论文";
                    evidence.discoveries.add(new ArxivScan.Discovery(id, kind, List.copyOf(versions)));
                });
            }
            if (!evidence.outcome.equals("采集失败")) evidence.outcome = "已提交";
            try (var run = c.prepareStatement("INSERT INTO paper_run VALUES (?,?,?::jsonb)")) {
                run.setObject(1, evidence.id);
                run.setTimestamp(2, Timestamp.from(evidence.startedAt));
                run.setString(3, HistoryDatabase.JSON.writeValueAsString(evidence));
                run.executeUpdate();
            }
            if (Thread.currentThread().isInterrupted() && !papers.isEmpty())
                throw new IOException("线程已中断，取消论文保存");
            ScanCommit.confirm(c);
            committed = true;
        } catch (SQLException failure) {
            // 关闭连接时的异常无法推翻 PostgreSQL 已返回的提交确认。
            if (!committed) throw failure;
        }
    }

    /** 一篇论文最高已观察版本的元数据、版本号清单与本机发现时间。 */
    record Item(ArxivPaper paper, List<Integer> versions, String firstSeen, String lastSeen, String verifiedPdfUrl) {}
    /** 对同一筛选条件的完整计数与当前页。 */
    record Page(long total, List<Item> items) {}

    /** 从同一可重复读快照取得数量和实际页。关键词按字面比较，不让百分号变成通配符。 */
    Page list(String q, String category, boolean updated, int page, int size) throws SQLException, IOException {
        return list(q,category,updated,page,size,"");
    }

    /** 可通过基础编号精确定位论文并列出所有已保存版本。 */
    Page list(String q,String category,boolean updated,int page,int size,String base) throws SQLException,IOException {
        String from = """
                FROM paper p CROSS JOIN LATERAL
                (SELECT metadata FROM paper_version WHERE base_id=p.base_id ORDER BY version DESC LIMIT 1) v
                WHERE (?='' OR jsonb_exists(metadata->'categories',?)) AND (?='' OR p.base_id=?)
                  AND (strpos(lower(p.base_id),lower(?))>0 OR strpos(lower(metadata->>'title'),lower(?))>0
                       OR strpos(lower(metadata->>'summary'),lower(?))>0)
                """;
        try (var c = DatabaseCommand.connect(env)) {
            prepare(c, true);
            var select = "SELECT metadata,first_seen,last_seen,ARRAY(SELECT version FROM paper_version WHERE base_id=p.base_id ORDER BY version) "
                    + from + " ORDER BY (metadata->>'" + (updated ? "updated" : "published")
                    + "')::timestamptz DESC,p.base_id LIMIT ? OFFSET ?";
            try (var count = c.prepareStatement("SELECT count(*) " + from); var rows = c.prepareStatement(select)) {
                for (var statement : List.of(count, rows)) {
                    statement.setString(1, category);
                    statement.setString(2, category);
                    statement.setString(3,base);
                    statement.setString(4,base);
                    for (int i = 5; i <= 7; i++) statement.setString(i, q);
                }
                rows.setInt(8, size);
                rows.setLong(9, (long) page * size);
                long total;
                try (var r = count.executeQuery()) { r.next(); total = r.getLong(1); }
                var items = new ArrayList<Item>();
                try (var r = rows.executeQuery()) {
                    while (r.next()) {
                        var paper = HistoryDatabase.JSON.readValue(r.getString(1), ArxivPaper.class);
                        items.add(new Item(paper, List.of((Integer[]) r.getArray(4).getArray()),
                                r.getTimestamp(2).toInstant().toString(), r.getTimestamp(3).toInstant().toString(),
                                paper.verifiedPdfUrl()));
                    }
                }
                return new Page(total, List.copyOf(items));
            }
        }
    }

    /** 从数据库返回最近二十次持久记录，保留失败时已知的覆盖证据。 */
    List<Map<String,Object>> recent() throws SQLException, IOException {
        try (var c = DatabaseCommand.connect(env)) {
            prepare(c, true);
            var result = new ArrayList<Map<String,Object>>();
            try (var s = c.createStatement(); var r = s.executeQuery(
                    "SELECT evidence FROM paper_run ORDER BY started_at DESC,id DESC LIMIT 20")) {
                while (r.next()) result.add(HistoryDatabase.JSON.readValue(r.getString(1),
                        new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {}));
            }
            return List.copyOf(result);
        }
    }
}
