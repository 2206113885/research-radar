/* 分析历史只记录科研输入和输出。每次 JDBC 操作使用独立短事务，网络等待期间连接已释放。 */
package researchradar;

import java.io.IOException;
import java.sql.*;
import java.util.*;
import com.fasterxml.jackson.core.type.TypeReference;

/** 每个任务先占据唯一行，再绑定实际输入，最后保存成功或脱敏失败。崩溃遗留行可供核对。 */
final class AnalysisHistory {
    private final Map<String,String> env;
    private final PaperStore papers;
    record Entry(UUID id,String provider,String baseId,int version,String mode,String started,String ended,String state,String model,String requestedModel,String actualModel) {}
    record Report(Entry entry,String provider,String template,String hash,String pdf,String parser,int first,int last,
                  int total,Map<String,Long> usage,List<PaperAnalysis.Claim> claims,String input) {}
    AnalysisHistory(Map<String,String> env) { this.env=Map.copyOf(env); papers=new PaperStore(env); }
    private Connection open(boolean read) throws SQLException {
        var c=DatabaseCommand.connect(env);
        try {
            papers.prepare(c,read);
            try(var s=c.createStatement(); var r=s.executeQuery("SELECT format_version FROM migration_state WHERE singleton")) {
                if(!r.next() || r.getInt(1)<5) throw new SQLException("需要分析模型 5","P0044");
            }
            return c;
        } catch(SQLException | RuntimeException error) { c.close(); throw error; }
    }
    /** 先由版本外键确认目标存在；启动阶段只写任务身份与模型，绝不写 OAuth 数据。 */
    void begin(UUID id,String base,int version,String mode,LlmProvider.Choice choice) throws SQLException {
        try(var c=open(false); var q=c.prepareStatement("""
                INSERT INTO paper_analysis(id,base_id,version,mode,requested_model,template,provider,started,state)
                VALUES(?,?,?,?,?,?,?,now(),'结果待确认')
                """)) {
            q.setObject(1,id); q.setString(2,base); q.setInt(3,version); q.setString(4,mode);
            q.setString(5,choice.model()); q.setString(6,PaperAnalysis.TEMPLATE); q.setString(7,choice.provider().label); q.executeUpdate(); c.commit();
        }
    }
    /** 在发给所选服务之前提交精确字节快照，旧版摘要日后更新仍能逐字复查。 */
    void bind(UUID id,PaperAnalysis.Source source) throws SQLException {
        try(var c=open(false); var q=c.prepareStatement("""
                UPDATE paper_analysis SET pdf=?,input_text=?,input_hash=? WHERE id=? AND input_hash IS NULL AND ended IS NULL
                """)) {
            q.setString(1,source.snapshot().pdf()); q.setString(2,source.input()); q.setString(3,source.hash());
            q.setObject(4,id); if(q.executeUpdate()!=1) throw new SQLException("分析输入登记冲突"); c.commit();
        }
    }
    /** 仅在 SQL 提交确认后向任务登记簿报告终态。失败的推理也可携带已返回的用量。 */
    void finish(UUID id,String state,LlmProvider.Output output,List<PaperAnalysis.Claim> claims) throws SQLException,IOException {
        try(var c=open(false); var q=c.prepareStatement("""
                UPDATE paper_analysis SET ended=now(),state=?,model=?,usage=?::jsonb,claims=?::jsonb WHERE id=? AND ended IS NULL
                """)) {
            q.setString(1,state); q.setString(2,output==null?null:output.model());
            q.setString(3,output==null?null:PlanHttp.JSON.writeValueAsString(output.usage()));
            q.setString(4,claims==null?null:PlanHttp.JSON.writeValueAsString(claims)); q.setObject(5,id);
            if(q.executeUpdate()!=1) throw new SQLException("分析终态登记冲突"); c.commit();
        }
    }
    private static Entry entry(ResultSet r) throws SQLException {
        var end=r.getTimestamp("ended");
        return new Entry(r.getObject("id",UUID.class),r.getString("provider"),r.getString("base_id"),r.getInt("version"),r.getString("mode"),
                r.getTimestamp("started").toInstant().toString(),end==null?null:end.toInstant().toString(),
                r.getString("state"),r.getString("display_model"),r.getString("requested_model"),r.getString("model"));
    }
    /** 列表只投影身份与摘要；只有主动查看一份报告才读取完整输入。 */
    List<Entry> list(String base,int version,int offset) throws SQLException {
        try(var c=open(true); var q=c.prepareStatement("""
                SELECT id,provider,base_id,version,mode,started,ended,state,model,requested_model,coalesce(model,requested_model) AS display_model
                FROM paper_analysis WHERE base_id=? AND version=? ORDER BY started DESC,id LIMIT 20 OFFSET ?
                """)) {
            q.setString(1,base); q.setInt(2,version); q.setInt(3,offset);
            var list=new ArrayList<Entry>();
            try(var r=q.executeQuery()) { while(r.next()) list.add(entry(r)); }
            return List.copyOf(list);
        }
    }

    /** 调查摘要检查同一论文的全部成功报告，区分当前论文版本与其他版本。 */
    String versionState(String base,int version) throws SQLException {
        try(var c=open(true); var q=c.prepareStatement("""
                SELECT CASE WHEN bool_or(version=?) THEN 'CURRENT' WHEN count(*)>0 THEN 'OTHER' ELSE 'NONE' END
                FROM paper_analysis WHERE base_id=? AND state='分析成功'
                """)) {
            q.setInt(1,version);q.setString(2,base);
            try(var rows=q.executeQuery()) { rows.next();return rows.getString(1); }
        }
    }
    Report report(UUID id) throws SQLException,IOException {
        try(var c=open(true); var q=c.prepareStatement("SELECT *,coalesce(model,requested_model) AS display_model FROM paper_analysis WHERE id=?")) {
            q.setObject(1,id);
            try(var r=q.executeQuery()) {
                if(!r.next()) throw new NoSuchElementException();
                var json=r.getString("input_text");
                var source=json==null ? null : PlanHttp.JSON.readValue(json,PaperAnalysis.Snapshot.class);
                if(source!=null && (!r.getString("base_id").equals(source.paper().baseId()) || r.getInt("version")!=source.paper().version()
                        || !r.getString("mode").equals(source.mode()) || !Objects.equals(r.getString("pdf"),source.pdf())
                        || !Objects.equals(r.getString("input_hash"),Fingerprints.hex(json))))
                    throw new IOException("分析快照与登记身份不一致");
                var pages=source==null ? Set.<Integer>of() : source.pages().keySet();
                String claims=r.getString("claims"),usage=r.getString("usage");
                return new Report(entry(r),r.getString("provider"),r.getString("template"),r.getString("input_hash"),
                        r.getString("pdf"),source==null?null:source.parser(),pages.isEmpty()?0:Collections.min(pages),
                        pages.isEmpty()?0:Collections.max(pages),source==null?0:source.total(),
                        usage==null?Map.of():PlanHttp.JSON.readValue(usage,new TypeReference<>(){}),
                        claims==null?List.of():PlanHttp.JSON.readValue(claims,new TypeReference<>(){}),json);
            }
        }
    }
}
