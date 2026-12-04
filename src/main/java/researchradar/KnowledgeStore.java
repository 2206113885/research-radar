/* 我的科研存储。全部查询只读本机业务表，用户内容在模型 11 的独立关系中更新。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import static researchradar.HistoryDatabase.JSON;
import static researchradar.KnowledgeTarget.invalid;

/** 用短 JDBC 事务管理收藏、分类、项目、个人选题和笔记。模块无远端服务依赖。 */
final class KnowledgeStore {
    /** UI 以固定大小分页，导出另用整体字节上限，不发布截断报告。 */
    static final int PAGE_SIZE = 20;
    private static final int EXPORT_ROWS = 500;
    /** 由连接在服务内部选择目标库，HTTP 不提供文件路径、库名或 SQL。 */
    private final Map<String, String> env;

    /** @param env 运行进程的固定数据库配置 */
    KnowledgeStore(Map<String, String> env) { this.env = Map.copyOf(env); }

    /** 持久化写入和一致的详情、导出快照共用超时与版本验证。 */
    private Connection open(boolean read) throws SQLException {
        var c = DatabaseCommand.connect(env);
        try {
            c.setReadOnly(read);
            if (read) c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            new HistoryDatabase(c,env.getOrDefault("RADAR_DB_SCHEMA","research_radar"));
            try (var sql=c.createStatement()) {
                sql.execute("SET LOCAL lock_timeout='3s'");
                sql.execute("SET LOCAL statement_timeout='30s'");
                try (var r=sql.executeQuery("SELECT format_version FROM migration_state WHERE singleton")) {
                    if (!r.next() || r.getInt(1)!=11) throw new SQLException("我的科研需要模型 11","P0050");
                }
            }
            return c;
        } catch (SQLException | RuntimeException failure) {
            try { c.close(); } catch (SQLException close) { failure.addSuppressed(close); }
            throw failure;
        }
    }

    /** 表单验证完毕后再接受接口调用。一个动作使用一个提交；旧报告只被 SELECT。 */
    ObjectNode edit(KnowledgeInput in) throws SQLException, IOException {
        try (var c=open(false)) {
            UUID id = switch (in.action()) {
                case "favorite" -> favorite(c,in);
                case "tag" -> tag(c,in);
                case "delete-tag" -> delete(c,in,"kb_tag");
                case "tag-link" -> tagLink(c,in);
                case "project" -> project(c,in);
                case "delete-project" -> delete(c,in,"kb_project");
                case "project-link" -> projectLink(c,in);
                case "save-opportunity" -> saveOpportunity(c,in);
                case "opportunity" -> opportunity(c,in);
                case "note" -> note(c,in);
                case "delete-note" -> delete(c,in,"kb_note");
                case "note-status" -> noteStatus(c,in);
                default -> throw invalid("未知编辑动作");
            };
            ScanCommit.confirm(c);
            return JSON.createObjectNode().put("id",id.toString());
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) throw invalid("名称已存在");
            if ("23503".equals(e.getSQLState())) throw invalid("关联目标不存在或已删除");
            throw e;
        }
    }

    /** 相同规范键共用一个引用行，并发重复创建只返回一个 ID。 */
    private static UUID target(Connection c, KnowledgeTarget ref) throws SQLException {
        return identity(c, """
                INSERT INTO kb_target(id,kind,target_key,title,source,href) VALUES (?,?,?,?,?,?)
                ON CONFLICT(kind,target_key) DO UPDATE SET target_key=excluded.target_key RETURNING id
                """, UUID.randomUUID(),ref.kind(),ref.key(),ref.title(),ref.source(),ref.href());
    }

    /** 取消收藏只移除收藏行及其标签链接。资料、项目引用和个人笔记仍可查。 */
    private static UUID favorite(Connection c,KnowledgeInput in) throws SQLException {
        in.fields("kind","key","value");
        String kind=in.text("kind",20,true), key=in.text("key",120,true);
        boolean selected=in.flag("value");
        if (selected) {
            UUID id=target(c,KnowledgeTarget.resolve(c,kind,key));
            update(c,"INSERT INTO kb_favorite(id) VALUES (?) ON CONFLICT DO NOTHING",id);
            return id;
        }
        var id=identity(c,"SELECT id FROM kb_target WHERE kind=? AND target_key=?",kind,key);
        update(c,"DELETE FROM kb_favorite WHERE id=?",id);
        return id;
    }

    /** 标签名可重命名，关系继续引用原 UUID。 */
    private static UUID tag(Connection c,KnowledgeInput in) throws SQLException {
        in.fields("id","name");
        UUID id=in.id("id",false);
        String name=in.text("name",60,true);
        return id==null ? identity(c,"INSERT INTO kb_tag(id,name) VALUES (?,?) RETURNING id",UUID.randomUUID(),name)
                : identity(c,"UPDATE kb_tag SET name=?,updated_at=clock_timestamp() WHERE id=? RETURNING id",name,id);
    }

    /** 设置收藏与标签的多对多关系，重复加入是幂等操作。 */
    private static UUID tagLink(Connection c,KnowledgeInput in) throws SQLException {
        in.fields("id","tag","value");
        UUID id=in.id("id",true), tag=in.id("tag",true);
        if (in.flag("value")) update(c,"INSERT INTO kb_favorite_tag(favorite,tag) VALUES (?,?) ON CONFLICT DO NOTHING",id,tag);
        else update(c,"DELETE FROM kb_favorite_tag WHERE favorite=? AND tag=?",id,tag);
        return id;
    }

    /** 项目状态由研究者定义，简介作为可编辑文本。 */
    private static UUID project(Connection c,KnowledgeInput in) throws SQLException {
        in.fields("id","title","goal","status");
        UUID id=in.id("id",false);
        String title=in.text("title",160,true), goal=in.text("goal",8000,false), state=in.text("status",60,true);
        return id==null ? identity(c,"INSERT INTO kb_project(id,title,goal,status) VALUES (?,?,?,?) RETURNING id",
                UUID.randomUUID(),title,goal,state)
                : identity(c,"UPDATE kb_project SET title=?,goal=?,status=?,updated_at=clock_timestamp() WHERE id=? RETURNING id",
                title,goal,state,id);
    }

    /** 同一资料可以链接到多个项目。解除时不写原始资料表。 */
    private static UUID projectLink(Connection c,KnowledgeInput in) throws SQLException {
        in.fields("id","kind","key","value");
        UUID project=in.id("id",true);
        String kind=in.text("kind",20,true),key=in.text("key",120,true);
        if (in.flag("value")) {
            UUID id=target(c,KnowledgeTarget.resolve(c,kind,key));
            update(c,"INSERT INTO kb_project_target(project,target) VALUES (?,?) ON CONFLICT DO NOTHING",project,id);
        } else update(c,"""
                DELETE FROM kb_project_target USING kb_target
                WHERE project=? AND target=kb_target.id AND kind=? AND target_key=?
                """,project,kind,key);
        return project;
    }

    /** 只从已经验证的原评价按位置选取标题。用户以后改名也不改变原选题定位。 */
    private static UUID saveOpportunity(Connection c,KnowledgeInput in) throws SQLException, IOException {
        in.fields("evaluation","position");
        UUID evaluation=in.id("evaluation",true);
        int position=in.position();
        try (var q=bind(c,"""
                SELECT result,evidence_hash,coalesce(actual_model,requested_model)
                FROM research_evaluation WHERE id=? AND status='validated'
                """,evaluation); var row=q.executeQuery()) {
            if (!row.next()) throw invalid("需要已通过校验的原始评价");
            var title=JSON.readTree(row.getString(1)).path("opportunities").path(position).path("titleZh").asText();
            if (title.isBlank()) throw invalid("原始选题位置不存在");
            if (title.codePointCount(0,title.length())>160)
                title=title.substring(0,title.offsetByCodePoints(0,160));
            return identity(c,"""
                    INSERT INTO kb_opportunity(id,evaluation,position,model,evidence_hash,title,status)
                    VALUES (?,?,?,?,?,?,'待评估') ON CONFLICT(evaluation,position)
                    DO UPDATE SET position=excluded.position RETURNING id
                    """,UUID.randomUUID(),evaluation,position,row.getString(3),row.getString(2),title);
        }
    }

    /** 行级锁使两个编辑者依次观察状态。状态变更与原因同一事务提交。 */
    private static UUID opportunity(Connection c,KnowledgeInput in) throws SQLException {
        in.fields("id","title","judgment","plan","status","reason");
        UUID id=in.id("id",true);
        String title=in.text("title",160,true), judgment=in.text("judgment",8000,false), plan=in.text("plan",8000,false);
        String status=in.text("status",60,true), reason=in.text("reason",1000,false);
        if (!KnowledgeInput.STATES.contains(status)) throw invalid("研究机会状态无效");
        try (var q=bind(c,"SELECT status FROM kb_opportunity WHERE id=? FOR UPDATE",id); var row=q.executeQuery()) {
            if (!row.next()) throw new NoSuchElementException();
            var previous=row.getString(1);
            if (!previous.equals(status))
                update(c,"INSERT INTO kb_status_event(opportunity,previous,current,reason) VALUES (?,?,?,?)",
                        id,previous,status,reason);
        }
        return identity(c,"""
                UPDATE kb_opportunity SET title=?,judgment=?,plan=?,status=?,updated_at=clock_timestamp() WHERE id=? RETURNING id
                """,title,judgment,plan,status,id);
    }

    /** 笔记可以独立存在，或关联一个已有引用。验证事项通过明确布尔值完成。 */
    private static UUID note(Connection c,KnowledgeInput in) throws SQLException {
        in.fields("id","parentType","parent","kind","title","body","completed");
        UUID id=in.id("id",false), parent=in.id("parent",false);
        String parentType=in.text("parentType",16,false), kind=in.text("kind",8,true);
        String title=in.text("title",160,true), body=in.text("body",8000,false);
        boolean completed=in.flag("completed");
        if (!java.util.List.of("","target","project","opportunity").contains(parentType)
                || parentType.isEmpty()!=(parent==null) || !kind.equals("NOTE") && !kind.equals("TASK")
                || kind.equals("NOTE") && completed) throw invalid("笔记类型、关联或任务状态无效");
        UUID target=parentType.equals("target")?parent:null, project=parentType.equals("project")?parent:null;
        UUID opportunity=parentType.equals("opportunity")?parent:null;
        return id==null ? identity(c,"""
                INSERT INTO kb_note(id,target,project,opportunity,kind,title,body,completed)
                VALUES (?,?,?,?,?,?,?,?) RETURNING id
                """,UUID.randomUUID(),target,project,opportunity,kind,title,body,completed)
                : identity(c,"""
                UPDATE kb_note SET target=?,project=?,opportunity=?,kind=?,title=?,body=?,completed=?,
                    updated_at=clock_timestamp() WHERE id=? RETURNING id
                """,target,project,opportunity,kind,title,body,completed,id);
    }

    /** 标记任务只写完成状态，保护另一浏览器刚保存的正文。 */
    private static UUID noteStatus(Connection c,KnowledgeInput in) throws SQLException {
        in.fields("id","completed");
        return identity(c,"""
                UPDATE kb_note SET completed=?,updated_at=clock_timestamp()
                WHERE id=? AND kind='TASK' RETURNING id
                """,in.flag("completed"),in.id("id",true));
    }

    /** 表名由动作分支固定，用户内容只作为 UUID 绑定。 */
    private static UUID delete(Connection c,KnowledgeInput in,String table) throws SQLException {
        in.fields("id");
        return identity(c,"DELETE FROM "+table+" WHERE id=? RETURNING id",in.id("id",true));
    }

    /** @return 某个业务键是否已收藏和当前引用 UUID，不触发外部查找 */
    ObjectNode favorite(String kind,String key) throws SQLException {
        try (var c=open(true); var q=bind(c,"""
                SELECT t.id,f.id IS NOT NULL FROM kb_target t LEFT JOIN kb_favorite f USING(id)
                WHERE kind=? AND target_key=?
                """,kind,key); var r=q.executeQuery()) {
            var row=JSON.createObjectNode();
            if (!r.next()) return row.putNull("id").put("selected",false);
            return row.put("id",r.getString(1)).put("selected",r.getBoolean(2));
        }
    }

    /** 收藏、项目、选题、笔记与标签使用有界 SQL 分页。笔记正文不作为 URL 检索条件。 */
    ObjectNode list(String section,String term,String kind,String source,UUID tag,boolean oldest,int page)
            throws SQLException,IOException {
        return list(section,term,kind,source,tag,oldest,page,null,null);
    }

    /** 收藏日期采用 UTC 首日零点至末日下一天零点的半开范围。 */
    ObjectNode list(String section,String term,String kind,String source,UUID tag,boolean oldest,int page,
                    java.sql.Timestamp from,java.sql.Timestamp until) throws SQLException,IOException {
        try (var c=open(true)) {
            String direction=oldest?" ASC":" DESC";
            return switch (section) {
                case "favorites" -> page(c, """
                        SELECT t.id,t.kind,t.target_key,t.title,t.source,t.href,f.created_at,f.updated_at,
                               (SELECT coalesce(jsonb_agg(jsonb_build_object('id',g.id,'name',g.name) ORDER BY g.name),'[]')
                                FROM kb_favorite_tag l JOIN kb_tag g ON g.id=l.tag WHERE l.favorite=f.id) AS tags,
                               CASE WHEN t.kind='PAPER' THEN (SELECT max(version) FROM paper_version WHERE base_id=t.target_key) END AS latest_version
                        FROM kb_favorite f JOIN kb_target t USING(id)
                        WHERE (?='' OR strpos(lower(t.title||' '||t.target_key),lower(?))>0) AND (?='' OR t.kind=?)
                          AND (?='' OR t.source=? OR t.kind='CANDIDATE' AND EXISTS(
                            SELECT 1 FROM source_evidence e WHERE e.g=t.candidate_ref AND e.channel=?))
                          AND (?::uuid IS NULL OR EXISTS(SELECT 1 FROM kb_favorite_tag WHERE favorite=f.id AND tag=?))
                          AND (?::timestamptz IS NULL OR f.created_at>=?)
                          AND (?::timestamptz IS NULL OR f.created_at<?)
                        ORDER BY f.created_at
                        """+direction+",t.id",page,term,term,kind,kind,source,source,source,tag,tag,from,from,until,until);
                case "projects" -> page(c,"""
                        SELECT id,title,status,updated_at FROM kb_project
                        WHERE strpos(lower(title),lower(?))>0 OR ?='' ORDER BY updated_at
                        """+direction+",id",page,term,term);
                case "opportunities" -> page(c,"""
                        SELECT id,title,status,left(judgment,160) AS judgment,updated_at,
                            (SELECT count(*) FROM kb_note n WHERE n.opportunity=o.id AND n.kind='TASK'
                             AND NOT n.completed) AS pending
                        FROM kb_opportunity o WHERE strpos(lower(title),lower(?))>0 OR ?='' ORDER BY updated_at
                        """+direction+",id",page,term,term);
                case "tags" -> page(c,"SELECT * FROM kb_tag ORDER BY lower(name),id",page);
                case "notes" -> page(c,"SELECT * FROM kb_note ORDER BY updated_at"+direction+",id",page);
                default -> throw new NoSuchElementException();
            };
        }
    }

    /** @return 用户记录及有序子项，导出调用用同一快照读取全部有界子项 */
    ObjectNode detail(String section,UUID id,int page,boolean export) throws SQLException,IOException {
        try (var c=open(true)) {
            String table=switch (section) {
                case "projects" -> "kb_project";
                case "opportunities" -> "kb_opportunity";
                case "favorites" -> "kb_target";
                default -> throw new NoSuchElementException();
            };
            var result=JSON.createObjectNode();
            var item=one(c,section.equals("favorites")?"""
                    SELECT t.id,t.kind,t.target_key,t.title,t.source,t.href
                    FROM kb_favorite f JOIN kb_target t USING(id) WHERE f.id=?
                    """:"SELECT * FROM "+table+" WHERE id=?",id);
            result.set("item",item);
            String field=switch (section) {case "projects" -> "project"; case "favorites" -> "target"; default -> "opportunity";};
            result.set("notes",children(c,"SELECT * FROM kb_note WHERE "+field+"=? ORDER BY updated_at DESC,id",id,page,export));
            if (section.equals("projects")) result.set("targets",children(c,"""
                    SELECT t.id,t.kind,t.target_key,t.title,t.source,t.href,m.created_at
                    FROM kb_project_target m JOIN kb_target t ON t.id=m.target
                    WHERE m.project=? ORDER BY m.created_at DESC,t.id
                    """,id,page,export));
            if (section.equals("opportunities")) {
                result.set("changes",children(c,"SELECT * FROM kb_status_event WHERE opportunity=? ORDER BY id DESC",id,page,export));
                var old=one(c,"""
                        SELECT id,owner_key,resource_version,evidence_hash,evidence_text,result FROM research_evaluation WHERE id=?
                        """,KnowledgeTarget.uuid(item.path("evaluation").asText()));
                var refs=JSON.createArrayNode();
                for (var evidence:JSON.readTree(old.path("evidence_text").asText()).path("evidence")) {
                    var ref=refs.addObject();
                    for (String key:java.util.List.of("id","type","owner","version","record","sha256"))
                        ref.set(key,evidence.path(key));
                }
                var original=JSON.readTree(old.path("result").asText()).path("opportunities").path(item.path("position").asInt());
                old=newReference(old,original.path("titleZh").asText());
                old.set("evidenceReferences",refs);
                result.set("original",old);
            }
            return result;
        }
    }

    /** 投影原 AI 标题及报告定位。原始输入、提案和原始研究数据都无需复制进导出。 */
    private static ObjectNode newReference(ObjectNode old,String title) {
        old.remove(java.util.List.of("result","evidence_text"));
        old.put("originalTitle",title);
        old.put("href","/research?report="+old.path("id").asText());
        return old;
    }

    /** 固定排序的分页行序列。API 与导出分别限制单次行数。 */
    private static ObjectNode children(Connection c,String sql,UUID id,int page,boolean export)
            throws SQLException,IOException {
        if (!export) return page(c,sql,page,id);
        var rows=query(c,sql+" LIMIT "+(EXPORT_ROWS+1),id);
        if (rows.size()>EXPORT_ROWS) throw invalid("导出超过资料条数上限");
        var result=JSON.createObjectNode().put("hasNext",false);
        result.set("items",rows);
        return result;
    }

    /** 多读一行判断是否还有后页，无需重新扫描整表计数。 */
    private static ObjectNode page(Connection c,String sql,int page,Object... params) throws SQLException,IOException {
        var rows=query(c,sql+" LIMIT "+(PAGE_SIZE+1)+" OFFSET "+page*20L,params);
        var result=JSON.createObjectNode().put("hasNext",rows.size()>PAGE_SIZE);
        if (rows.size()>PAGE_SIZE) rows.remove(PAGE_SIZE);
        result.set("items",rows);
        return result;
    }

    /** PostgreSQL 按列投影为 JSON，用户正文原样保存在对应的列。 */
    private static ArrayNode query(Connection c,String sql,Object... params) throws SQLException,IOException {
        try (var q=bind(c,"SELECT to_jsonb(v) FROM ("+sql+") v",params); var rows=q.executeQuery()) {
            var values=JSON.createArrayNode();
            while (rows.next()) values.add(JSON.readTree(rows.getString(1)));
            return values;
        }
    }

    /** 找不到指定的用户记录返回 404。 */
    private static ObjectNode one(Connection c,String sql,Object... params) throws SQLException,IOException {
        JsonNode first=query(c,sql,params).get(0);
        if (!(first instanceof ObjectNode row)) throw new NoSuchElementException();
        return row;
    }

    /** 执行绑定参数的 INSERT/UPDATE/DELETE，通常用于连接表。 */
    private static void update(Connection c,String sql,Object... params) throws SQLException {
        try (var q=bind(c,sql,params)) { q.executeUpdate(); }
    }

    /** @return SQL RETURNING 的稳定 UUID */
    private static UUID identity(Connection c,String sql,Object... params) throws SQLException {
        try (var q=bind(c,sql,params); var row=q.executeQuery()) {
            if (!row.next()) throw new NoSuchElementException();
            return row.getObject(1,UUID.class);
        }
    }

    /** 只绑定值。SQL 模板由固定业务分支提供。 */
    private static PreparedStatement bind(Connection c,String sql,Object... params) throws SQLException {
        var statement=c.prepareStatement(sql);
        try {
            for (int i=0;i<params.length;i++) statement.setObject(i+1,params[i]);
            return statement;
        } catch (SQLException e) {
            try { statement.close(); } catch(SQLException close) { e.addSuppressed(close); }
            throw e;
        }
    }
}
