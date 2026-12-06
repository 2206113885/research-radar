/* 关联数据库事务：追加声明与核验事件，查询时生成正向或逆向的只读投影。 */
package researchradar;

import java.io.IOException;
import java.sql.*;
import java.time.Clock;
import java.util.*;
import static researchradar.RelationLookup.State.*;

/** 批量写入一轮证据。网络调用发生在两个短事务之间，各类旧业务表只读。 */
final class RelationStore {
    /** 直接沿用进程选择的本机 schema 和数据库连接。 */
    private final Map<String,String> env;
    private final Clock clock;

    /** @param env 现有 JDBC 连接配置 @param clock 观察与核验的 UTC 时钟 */
    RelationStore(Map<String,String> env,Clock clock) { this.env=Map.copyOf(env); this.clock=clock; }

    /** 一条原始边和最近核验可以同时展示，逆向视图保留原始声明者。 */
    record Edge(long id,String source,RelationEvidence evidence,String extractedAt) {}
    record Event(UUID id,String action,String source,Long edgeId,String finishedAt,RelationLookup.Result result) {}
    record Row(Edge edge,boolean incoming,String sourceHref,RelationSources.Target target,
               RelationLookup.State state,Event verification,String official) {}
    record View(List<Row> rows,boolean hasNext,boolean benchmark,String official,boolean active,boolean enabled) {}

    /** 低模型仅在进入本模块时给出明确提示。已有入口继续沿用自己的模型下界。 */
    private Connection open(boolean read) throws SQLException {
        var c=DatabaseCommand.connect(env);
        try {
            c.setReadOnly(read);
            if (read) c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            new HistoryDatabase(c,env.getOrDefault("RADAR_DB_SCHEMA","research_radar"));
            try (var sql=c.createStatement()) {
                sql.execute("SET LOCAL lock_timeout='3s'");
                sql.execute("SET LOCAL statement_timeout='30s'");
                try (var r=sql.executeQuery("SELECT format_version FROM migration_state WHERE singleton")) {
                    if (!r.next() || r.getInt(1)<7 || r.getInt(1)>HistoryDatabase.MODEL_VERSION)
                        throw new SQLException("资源关联需要显式升级至关系模型 7","P0046");
                }
            }
            return c;
        } catch (SQLException | RuntimeException failure) { c.close(); throw failure; }
    }

    /** 接纳前核对实际来源；不在请求线程上等待平台。 */
    RelationSources.Source source(RelationSources.Node node) throws SQLException,IOException {
        try (var c=open(true)) { return new RelationSources(c).read(node,false); }
    }

    /** 接纳前确保边存在且属于所给的来源页面。 */
    void checkEdge(long id) throws SQLException,IOException {
        try (var c=open(true)) { edge(c,id); }
    }

    /** 文献动作只需要模型 7，不要求论文已经入库。 */
    void ready() throws SQLException { open(true).close(); }

    /** 本地提取在一个只读快照完成，插入时把重复边与重复操作区分开。 */
    void extract(UUID task,RelationSources.Node node) throws SQLException,IOException {
        List<RelationEvidence> edges;
        try (var c=open(true)) { edges=new RelationSources(c).read(node,true).evidence(); }
        save(task,"extract",node.key(),null,result(EXTRACTED,"本地证据提取完成"),edges);
    }

    /** 外部补充使用用户所选节点的官方身份，结果和追加边同事务保存。 */
    void enrich(UUID task,RelationSources.Node node,RelationSources.Source source,RelationLookup lookup)
            throws SQLException,IOException {
        var found=lookup.verify(source.official(),source.stableId()!=null && !source.stableId().isBlank()
                && source.official().kind()==RelationIdentity.Kind.GITHUB ? source.stableId() : null,true);
        if (source.official().kind()==RelationIdentity.Kind.HUB && !source.stableId().isBlank()
                && !found.result().works().isEmpty() && !source.stableId().equals(found.result().works().getFirst().stableId())) {
            save(task,"enrich",node.key(),null,new RelationLookup.Result(CONFLICT,"Hub 内部仓库身份冲突",
                    found.result().query(),found.result().attempts(),found.result().works(),0),List.of());
            return;
        }
        save(task,"enrich",node.key(),null,found.result(),found.edges());
    }

    /** 相同 ID 的 DOI、仓库或版本单独核对。两端已有证据时优先使用本地结果。 */
    void verify(UUID task,long id,RelationLookup lookup) throws SQLException,IOException {
        final Edge edge;
        final List<RelationSources.Target> targets;
        RelationLookup.Result answer;
        try (var c=open(true)) {
            edge=edge(c,id);
            var source=RelationSources.Node.stored(edge.source());
            targets=new RelationSources(c).resolve(edge.evidence().target());
            if (edge.evidence().target()==null) answer=result(INVALID,"原文缺少受支持的有效标识");
            else if (targets.size()>1) answer=result(CONFLICT,"多个本机身份主张该标识");
            else if (!targets.isEmpty() && !targets.getFirst().formerPath()) {
                boolean explicit=explicitRelease(edge) || reciprocal(c,edge,targets.getFirst().node(),source);
                var target=targets.getFirst();
                var work=new RelationLookup.Work("LOCAL_TARGET",target.node().key(),"",target.href(),target.stableId());
                answer=new RelationLookup.Result(explicit ? RELATION_VERIFIED : TARGET_FOUND,
                        explicit ? "明确声明与目标身份均已核对" : "本机目标身份已找到",
                        edge.evidence().target().label(),List.of(),List.of(work),0);
            } else answer=null;
        }
        if (answer==null) {
            answer=lookup.verify(edge.evidence().target(),targets.isEmpty() ? null : targets.getFirst().stableId(),false).result();
            if (answer.state()==TARGET_FOUND && explicitRelease(edge))
                answer=new RelationLookup.Result(RELATION_VERIFIED,"明确发布声明与官方目标身份均已核对",
                        answer.query(),answer.attempts(),answer.works(),0);
        }
        save(task,"verify",edge.source(),id,answer,List.of());
    }

    /** 明确声明须来自已核对的具体 arXiv 版本及作者标记的字段。普通提及永远保持原类型。 */
    private static boolean explicitRelease(Edge edge) {
        var evidence=edge.evidence();
        return evidence.origin().field().endsWith("#arxiv:comment") && switch (evidence.type()) {
            case HUB_DATASET,REPRODUCTION -> true;
            default -> false;
        };
    }

    /** DataCite 配对必须方向互补、使用明确关系同义对，并回到同一个来源身份。 */
    private static boolean reciprocal(Connection c,Edge edge,RelationSources.Node target,RelationSources.Node source)
            throws SQLException,IOException {
        String inverse=switch (edge.evidence().statement()) {
            case "IsSupplementTo" -> "IsSupplementedBy";
            case "IsSupplementedBy" -> "IsSupplementTo";
            case "IsVersionOf" -> "HasVersion";
            case "HasVersion" -> "IsVersionOf";
            case "IsNewVersionOf" -> "IsPreviousVersionOf";
            case "IsPreviousVersionOf" -> "IsNewVersionOf";
            case "Cites" -> "IsCitedBy";
            case "IsCitedBy" -> "Cites";
            case "References" -> "IsReferencedBy";
            case "IsReferencedBy" -> "References";
            default -> "";
        };
        if (inverse.isEmpty() || source.equals(target)) return false;
        var aliases=new RelationSources(c).read(source,false).aliases();
        String filter=target.version()==null && target.kind().equals("paper") ? "left(source_key,length(?)+1)=? || ':'" : "source_key=?";
        try (var q=c.prepareStatement("SELECT evidence::text FROM relation_edge WHERE " + filter
                + " AND evidence->>'statement'=? AND target_key=ANY(?)")) {
            int index=1;
            q.setString(index++,target.key());
            if (target.version()==null && target.kind().equals("paper")) q.setString(index++,target.key());
            q.setString(index++,inverse);
            q.setArray(index,c.createArrayOf("text",aliases.stream().map(RelationIdentity::key).toArray(String[]::new)));
            try (var r=q.executeQuery()) { return r.next(); }
        }
    }

    /** 文献查询的模式、原文、请求及候选同一行持久化。 */
    void literature(UUID task,String mode,String query,RelationLookup lookup) throws SQLException,IOException {
        save(task,"literature",mode,null,lookup.literature(mode,query),List.of());
    }

    /** 记录后台执行失败，确保页面重启后也能核对已登记的诊断。 */
    void failure(UUID task,String action,String source,Long edge,String diagnostic) throws SQLException,IOException {
        save(task,action,source,edge,result(FAILED,diagnostic),List.of());
    }

    /** 指纹由不可变证据和有方向的来源共同决定。并发重提取时唯一索引裁决。 */
    private void save(UUID id,String action,String source,Long edge,RelationLookup.Result result,List<RelationEvidence> edges)
            throws SQLException,IOException {
        if (edges.size()>4000) throw new IOException("本次关联证据超过 4000 条");
        try (var c=open(false);
             var insert=c.prepareStatement("""
                     INSERT INTO relation_edge(fingerprint,source_key,target_key,evidence,extracted_at)
                     VALUES (?,?,?,?::jsonb,?) ON CONFLICT(fingerprint) DO NOTHING
                     """);
             var event=c.prepareStatement("""
                     INSERT INTO relation_event(id,action,source_key,edge_id,finished_at,result)
                     VALUES (?,?,?,?,?,?::jsonb)
                     """)) {
            var now=Timestamp.from(clock.instant());
            for (var evidence : edges) {
                String json=HistoryDatabase.JSON.writeValueAsString(evidence);
                insert.setString(1,RelationEvidence.hash(source + "\n" + json));
                insert.setString(2,source); insert.setString(3,evidence.target()==null ? null : evidence.target().key());
                insert.setString(4,json); insert.setTimestamp(5,now); insert.addBatch();
            }
            int added=0;
            for (int count : insert.executeBatch()) if (count==1) added++;
            var summary=new RelationLookup.Result(result.state(),result.message(),result.query(),result.attempts(),result.works(),added);
            event.setObject(1,id); event.setString(2,action); event.setString(3,source); event.setObject(4,edge);
            event.setTimestamp(5,now); event.setString(6,HistoryDatabase.JSON.writeValueAsString(summary));
            event.executeUpdate();
            c.commit();
        }
    }

    /** 同一方向保存一次；终点详情按真实别名反查并显示原始声明者。 */
    View list(RelationSources.Node node,int page,boolean active,boolean enabled) throws SQLException,IOException {
        try (var c=open(true)) { return list(c,node,page,active,enabled); }
    }

    /** 在调用方的只读快照中解析边及核验状态，避免科研证据跨读取时点拼接。 */
    static View list(Connection c,RelationSources.Node node,int page,boolean active,boolean enabled) throws SQLException,IOException {
        var sources=new RelationSources(c);
        var input=sources.read(node,false);
        var aliases=input.aliases().stream().map(RelationIdentity::key).toArray(String[]::new);
        var rows=new ArrayList<Row>();
        try (var q=c.prepareStatement("""
                SELECT id,source_key,evidence::text,extracted_at FROM relation_edge
                WHERE source_key=? OR target_key=ANY(?) ORDER BY id DESC LIMIT 21 OFFSET ?
                """)) {
            q.setString(1,node.key()); q.setArray(2,c.createArrayOf("text",aliases)); q.setLong(3,(long)page*20);
            try (var r=q.executeQuery()) {
                while (r.next()) rows.add(resolve(c,sources,node,edge(r)));
            }
        }
        return new View(List.copyOf(rows.subList(0,Math.min(rows.size(),20))),rows.size()>20,input.benchmark(),
                input.official()==null ? null : input.official().url(),active,enabled);
    }

    /** 待核对论文的来源键及目标别名仅用来补查当前调查对象的边。 */
    record Endpoints(String[] sources,String[] targets) {}

    /** 近期目录、明确历史边、固定快照的出边和候选论文边分别查询，互不消耗各自的页数。 */
    static List<Row> evidence(Connection c,RelationSources.Node node,Object[] ids,String[] origins,Endpoints papers)
            throws SQLException,IOException {
        var sources=new RelationSources(c);
        var aliases=sources.read(node,false).aliases().stream().map(RelationIdentity::key).toArray(String[]::new);
        var rows=new ArrayList<Row>();
        try (var q=c.prepareStatement("""
                WITH owned AS NOT MATERIALIZED (
                    SELECT id,source_key,target_key,evidence,extracted_at FROM relation_edge
                    WHERE source_key=? OR target_key=ANY(?)
                ), matches AS (
                    (SELECT * FROM owned ORDER BY id DESC LIMIT 20)
                    UNION SELECT * FROM owned WHERE id=ANY(?)
                    UNION (SELECT * FROM owned WHERE source_key=? AND evidence#>>'{origin,snapshot}'=ANY(?)
                           ORDER BY id DESC LIMIT 30)
                    UNION (SELECT DISTINCT ON (source_key) * FROM owned WHERE source_key=ANY(?) ORDER BY source_key,id DESC)
                    UNION (SELECT DISTINCT ON (target_key) * FROM owned WHERE source_key=? AND target_key=ANY(?)
                           ORDER BY target_key,id DESC)
                ) SELECT id,source_key,evidence::text,extracted_at FROM matches ORDER BY id DESC
                """)) {
            q.setString(1,node.key()); q.setArray(2,c.createArrayOf("text",aliases));
            q.setArray(3,c.createArrayOf("int8",ids));
            q.setString(4,node.key()); q.setArray(5,c.createArrayOf("text",origins));
            q.setArray(6,c.createArrayOf("text",papers.sources()));
            q.setString(7,node.key()); q.setArray(8,c.createArrayOf("text",papers.targets()));
            try (var r=q.executeQuery()) { while (r.next()) rows.add(resolve(c,sources,node,edge(r))); }
        }
        return List.copyOf(rows);
    }

    /** 两种读取共用官方核验及冲突规则，原有出边和逆向身份语义保持一致。 */
    private static Row resolve(Connection c,RelationSources sources,RelationSources.Node node,Edge edge)
            throws SQLException,IOException {
        var verification=latest(c,edge.id());
        var evidence=edge.evidence();
        var targets=sources.resolve(evidence.target());
        var target=targets.size()==1 ? targets.getFirst() : null;
        var state=evidence.target()==null ? INVALID : targets.size()>1 ? CONFLICT
                : target!=null && !target.formerPath() ? TARGET_FOUND : UNVERIFIED;
        if (evidence.type()==RelationEvidence.Type.CLUE && state==UNVERIFIED) state=EXTRACTED;
        if (verification!=null && state!=CONFLICT) state=verification.result().state();
        if (target!=null && target.formerPath() && (verification==null || verification.result().works().stream().noneMatch(
                work -> !target.stableId().isEmpty() && target.stableId().equals(work.stableId()))))
            return new Row(edge,!edge.source().equals(node.key()),RelationSources.Node.stored(edge.source()).href(),
                    null,state,verification,evidence.target()==null ? null : evidence.target().url());
        return new Row(edge,!edge.source().equals(node.key()),RelationSources.Node.stored(edge.source()).href(),
                target,state,verification,evidence.target()==null ? null : evidence.target().url());
    }

    /** 读取可跨进程重启追踪的任务结果。 */
    Event event(UUID id) throws SQLException,IOException {
        try (var c=open(true); var q=c.prepareStatement("SELECT * FROM relation_event WHERE id=?")) {
            q.setObject(1,id);
            try (var r=q.executeQuery()) { return r.next() ? event(r) : null; }
        }
    }

    /** 仅显示最近的搜索事件摘要及其实际返回的十条以内候选。 */
    List<Event> literature() throws SQLException,IOException {
        try (var c=open(true); var q=c.prepareStatement("""
                SELECT * FROM relation_event WHERE action='literature' ORDER BY finished_at DESC,id LIMIT 20
                """); var r=q.executeQuery()) {
            var out=new ArrayList<Event>();
            while (r.next()) out.add(event(r));
            return List.copyOf(out);
        }
    }

    private static RelationLookup.Result result(RelationLookup.State state,String diagnostic) {
        return new RelationLookup.Result(state,diagnostic,"",List.of(),List.of(),0);
    }
    private static Edge edge(Connection c,long id) throws SQLException,IOException {
        try (var q=c.prepareStatement("SELECT id,source_key,evidence::text,extracted_at FROM relation_edge WHERE id=?")) {
            q.setLong(1,id);
            try (var r=q.executeQuery()) { if (r.next()) return edge(r); }
        }
        throw new NoSuchElementException();
    }
    private static Edge edge(ResultSet r) throws SQLException,IOException {
        return new Edge(r.getLong(1),r.getString(2),HistoryDatabase.JSON.readValue(r.getString(3),RelationEvidence.class),
                r.getTimestamp(4).toInstant().toString());
    }
    private static Event latest(Connection c,long id) throws SQLException,IOException {
        try (var q=c.prepareStatement("""
                SELECT * FROM relation_event WHERE edge_id=? ORDER BY finished_at DESC,id LIMIT 1
                """)) {
            q.setLong(1,id);
            try (var r=q.executeQuery()) { return r.next() ? event(r) : null; }
        }
    }
    private static Event event(ResultSet r) throws SQLException,IOException {
        return new Event(r.getObject("id",UUID.class),r.getString("action"),r.getString("source_key"),
                (Long)r.getObject("edge_id"),r.getTimestamp("finished_at").toInstant().toString(),
                HistoryDatabase.JSON.readValue(r.getString("result"),RelationLookup.Result.class));
    }
}
