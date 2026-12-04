/* 独立科研机会历史。输入登记和结果写入各为一个短事务，推理期间不持有数据库连接。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.sql.*;
import java.util.*;

/** PostgreSQL 持久化适配器。记录格式和凭据配置分离，历史可跨进程重启审阅。 */
final class ResearchOpportunityStore {
    private static final int PAGE=20;
    private final Map<String,String> env;
    ResearchOpportunityStore(Map<String,String> env) { this.env=Map.copyOf(env); }

    /** 只读证据与历史使用可重复读；保存使用数据库单行和显式提交。 */
    Connection open(boolean read) throws SQLException {
        var c=DatabaseCommand.connect(env);
        try {
            c.setReadOnly(read);
            if (read) c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            new HistoryDatabase(c,env.getOrDefault("RADAR_DB_SCHEMA","research_radar"));
            try (var s=c.createStatement()) {
                s.execute("SET LOCAL lock_timeout='3s'");
                s.execute("SET LOCAL statement_timeout='30s'");
                try (var r=s.executeQuery("SELECT format_version FROM migration_state WHERE singleton")) {
                    if (!r.next() || r.getInt(1)<9 || r.getInt(1)>HistoryDatabase.MODEL_VERSION) throw new SQLException("科研机会需要模型 9","P0048");
                }
            }
            return c;
        } catch (SQLException | RuntimeException e) { c.close(); throw e; }
    }

    /** 历史索引省略大段输入。pending 在重启后表示结果待确认。 */
    record Entry(UUID id,String resource,String version,String provider,String recipient,String requestedModel,String actualModel,
                 String template,String startedAt,String endedAt,String status,Integer requests,Long elapsedMillis,String diagnostic) {}
    record Report(Entry entry,String evidence,String sha256,String terminal,JsonNode usage,JsonNode evaluation) {}
    record Page(List<Entry> entries,boolean hasNext) {}

    /** 先持久化预览过的证据及模型目标，再允许后台发送。 */
    void begin(UUID id,ResearchEvidence.Snapshot snapshot,LlmProvider.Choice choice) throws SQLException {
        try (var c=open(false); var q=c.prepareStatement("""
                INSERT INTO research_evaluation(id,owner_key,resource_version,evidence_text,evidence_hash,
                  provider,recipient,requested_model,template,status) VALUES(?,?,?,?,?,?,?,?,?,'pending')
                """)) {
            q.setObject(1,id); q.setString(2,snapshot.owner()); q.setString(3,snapshot.version());
            q.setString(4,snapshot.input()); q.setString(5,snapshot.hash());
            q.setString(6,choice.provider().label); q.setString(7,choice.recipient()); q.setString(8,choice.model());
            q.setString(9,ResearchEvaluation.TEMPLATE); q.executeUpdate(); c.commit();
        }
    }

    /** 终态只追加一次；模型响应包括实际用量，缺失的用量保持未知。 */
    void finish(UUID id,String status,int requests,long elapsed,String diagnostic,String terminal,
                LlmProvider.Output output,String result) throws SQLException,IOException {
        try (var c=open(false); var q=c.prepareStatement("""
                UPDATE research_evaluation SET status=?,ended_at=greatest(started_at,clock_timestamp()),requests=?,elapsed_ms=?,
                  diagnostic=?,terminal=?,actual_model=?,usage=?::jsonb,result=? WHERE id=? AND status='pending'
                """)) {
            q.setString(1,status); q.setInt(2,requests); q.setLong(3,elapsed); q.setString(4,diagnostic); q.setString(5,terminal);
            q.setString(6,output==null?null:output.model());
            q.setString(7,output==null || output.usage().isEmpty()?null:PlanHttp.JSON.writeValueAsString(output.usage()));
            q.setString(8,result); q.setObject(9,id);
            if (q.executeUpdate()!=1) throw new SQLException("科研评价终态登记冲突");
            c.commit();
        }
    }

    /** 同一机会同时匹配方向和可行性。元数据和失败记录仍可通过不带评价筛选的列表浏览。 */
    Page list(String owner,String direction,String type,String feasibility,int page) throws SQLException {
        try (var c=open(true); var q=c.prepareStatement("""
                SELECT id,owner_key,resource_version,provider,recipient,requested_model,actual_model,
                  template,started_at,ended_at,status,requests,elapsed_ms,diagnostic
                FROM research_evaluation WHERE (?='' OR owner_key=?)
                  AND (?='' OR EXISTS (SELECT 1 FROM jsonb_array_elements(result::jsonb->'classification') t WHERE t->>'type'=?))
                  AND (?='' AND ?='' OR EXISTS (SELECT 1 FROM jsonb_array_elements(result::jsonb->'opportunities') o
                    WHERE (?='' OR o->>'direction'=?) AND (?='' OR o->>'feasibility'=?)))
                ORDER BY started_at DESC,id LIMIT 21 OFFSET ?
                """)) {
            int i=0;
            for (String s:List.of(owner,owner,type,type,direction,feasibility,direction,direction,feasibility,feasibility)) q.setString(++i,s);
            q.setLong(++i,(long)page*PAGE);
            var list=new ArrayList<Entry>();
            try (var r=q.executeQuery()) { while (r.next()) list.add(entry(r)); }
            boolean next=list.size()>PAGE;
            return new Page(List.copyOf(next?list.subList(0,PAGE):list),next);
        }
    }

    /** 精确输入字节、身份和哈希一致后才交付报告或导出。 */
    Report report(UUID id) throws SQLException,IOException {
        try (var c=open(true); var q=c.prepareStatement("SELECT * FROM research_evaluation WHERE id=?")) {
            q.setObject(1,id);
            try (var r=q.executeQuery()) {
                if (!r.next()) throw new NoSuchElementException();
                var entry=entry(r);
                String raw=r.getString("evidence_text"), hash=r.getString("evidence_hash"), data=r.getString("result"), usage=r.getString("usage");
                var evidence=HistoryDatabase.JSON.readTree(raw);
                if (!hash.equals(Fingerprints.hex(raw)) || !entry.resource().equals(evidence.path("resource").asText())
                        || !entry.version().equals(evidence.path("version").asText())) throw new IOException("科研证据快照校验失败");
                return new Report(entry,raw,hash,r.getString("terminal"),usage==null?null:PlanHttp.JSON.readTree(usage),
                        data==null?null:PlanHttp.JSON.readTree(data));
            }
        }
    }

    private static Entry entry(ResultSet r) throws SQLException {
        var end=r.getTimestamp("ended_at");
        return new Entry(r.getObject("id",UUID.class),r.getString("owner_key"),r.getString("resource_version"),
                r.getString("provider"),r.getString("recipient"),r.getString("requested_model"),r.getString("actual_model"),
                r.getString("template"),r.getTimestamp("started_at").toInstant().toString(),
                end==null?null:end.toInstant().toString(),r.getString("status"),r.getObject("requests",Integer.class),
                r.getObject("elapsed_ms",Long.class),r.getString("diagnostic"));
    }
}
