/* 模型 8 数据访问层。把清单证据、文件缓存登记与每次 EDA 分别追加，旧表仅供身份查阅。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.sql.*;
import java.time.Instant;
import java.util.*;

/** 每项业务操作独立连接 PostgreSQL。事务提交前不向前端宣称写入成功。 */
final class DataAnalysisStore {
    private final Map<String,String> env;
    DataAnalysisStore(Map<String,String> env) { this.env=Map.copyOf(env); }

    /** 浏览历史使用轻量索引，原始响应和统计通过单条证据入口读取。 */
    record Summary(UUID id,String kind,String at,String status,UUID fileId) {}
    record View(List<DataPlatforms.Target> targets,List<Summary> inspections,List<Summary> files,List<Summary> reports,
                AnalysisVersion analysisVersion,Map<UUID,AnalysisVersion> reportVersions) {}
    record FileRef(UUID id,UUID inspectionId,String at,DataFiles.Stored data) {}
    /** 多份报告的摘要优先显示已确认的当前版本，其次显示已确认的其他版本。 */
    enum AnalysisVersion { CURRENT, OTHER, UNKNOWN, NONE }

    /** 位置与候选组共同构成快照身份。零基序号来自原历史, 不接受外部平台参数。 */
    record Snapshot(int source,int number) {
        static Snapshot parse(String raw) {
            if (!raw.matches("(0|[1-9][0-9]{0,9}):(0|[1-9][0-9]{0,9})"))
                throw new WebCandidateQuery.InvalidParameter("候选快照编号无效");
            var parts=raw.split(":");
            return new Snapshot(WebService.number(parts[0]),WebService.number(parts[1]));
        }
        String key() { return source+":"+number; }
    }

    /** @param owner 已验证的候选或科研资源键 @param page 历史页码 */
    View view(RelationSources.Node owner,int page) throws SQLException,IOException {
        return view(owner,page,null,null);
    }

    /** 清单使用选定版本。分析历史仍按资源查阅，当前版本状态从全部有效报告判断。 */
    View view(RelationSources.Node owner,int page,Long observation,Snapshot snapshot) throws SQLException,IOException {
        return view(owner,page,observation,snapshot,null);
    }

    /** 深链接中的报告可能比当前页更早，同一只读快照也给它计算版本归属。 */
    View view(RelationSources.Node owner,int page,Long observation,Snapshot snapshot,UUID report) throws SQLException,IOException {
        if (observation!=null && snapshot!=null) throw new WebCandidateQuery.InvalidParameter("只能指定一种版本身份");
        try (var c=connection(true)) {
            var targets=snapshot!=null?fixedTargets(c,owner,snapshot):observation!=null
                    ?fixedTargets(c,owner,observation):targets(c,owner);
            var reports=summaries(c,owner.key(),"data_profile","'profile'","finished_at","status","file_id",page);
            var visible=new ArrayList<>(reports);
            if (report!=null && visible.stream().noneMatch(row->report.equals(row.id())))
                selectedReport(c,owner.key(),report).ifPresent(visible::add);
            var versions=reportVersions(c,owner.key(),targets,visible);
            return new View(targets,
                    summaries(c,owner.key(),"data_inspection","kind","created_at","NULL","NULL::uuid",page),
                    summaries(c,owner.key(),"data_file","'file'","created_at","NULL","NULL::uuid",page),
                    reports,versions.aggregate(),versions.onPage());
        }
    }

    private static Optional<Summary> selectedReport(Connection c,String owner,UUID report) throws SQLException {
        try(var q=c.prepareStatement("SELECT file_id,status,finished_at FROM data_profile WHERE owner_key=? AND id=?")) {
            q.setString(1,owner);q.setObject(2,report);
            try(var rows=q.executeQuery()) {
                return rows.next()?Optional.of(new Summary(report,"profile",rows.getTimestamp(3).toInstant().toString(),
                        rows.getString(2),rows.getObject(1,UUID.class))):Optional.empty();
            }
        }
    }

    List<DataPlatforms.Target> targets(RelationSources.Node owner) throws SQLException,IOException {
        try (var c=connection(true)) { return targets(c,owner); }
    }

    /** 通过资源 ID 与观察 ID 一起限定。旧 GitHub 观察没有提交 SHA，所以不推断固定清单。 */
    List<DataPlatforms.Target> fixedTargets(RelationSources.Node owner,long observation) throws SQLException,IOException {
        try (var c=connection(true)) { return fixedTargets(c,owner,observation); }
    }

    List<DataPlatforms.Target> fixedTargets(RelationSources.Node owner,Snapshot snapshot) throws SQLException,IOException {
        try (var c=connection(true)) { return fixedTargets(c,owner,snapshot); }
    }

    /** 必须读到当前组内具体来源与快照，缺少时直接返回未找到。 */
    private static List<DataPlatforms.Target> fixedTargets(Connection c,RelationSources.Node owner,Snapshot snapshot)
            throws SQLException,IOException {
        if (!owner.kind().equals("candidate")) throw new WebCandidateQuery.InvalidParameter("只有数据集候选有元数据快照");
        try (var q=c.prepareStatement("""
                SELECT m.metadata::text,e.channel,e.raw_id FROM metadata_snapshot m JOIN source_evidence e USING(g,s)
                WHERE m.g=? AND m.s=? AND m.n=?
                """)) {
            q.setLong(1,Long.parseLong(owner.id())); q.setInt(2,snapshot.source()); q.setInt(3,snapshot.number());
            try (var rows=q.executeQuery()) {
                if (!rows.next()) throw new NoSuchElementException();
                var item=HistoryDatabase.JSON.readValue(rows.getString(1),DatasetCandidate.class);
                if (!item.channel().name().equals(rows.getString(2)) || !item.recordId().equals(rows.getString(3)))
                    throw new IOException("候选快照与存档来源身份不一致");
                return List.of(candidateTarget(item,snapshot.key()));
            }
        }
    }

    private static List<DataPlatforms.Target> fixedTargets(Connection c,RelationSources.Node owner,long observation)
            throws SQLException,IOException {
        if (!owner.kind().equals("resource")) throw new WebCandidateQuery.InvalidParameter("只有仓库有观察编号");
        try (var q=c.prepareStatement("""
                SELECT r.source,o.snapshot::text FROM resource_observation o JOIN resource_identity r ON r.id=o.resource_id
                WHERE o.resource_id=? AND o.seq=?
                """)) {
            q.setLong(1,Long.parseLong(owner.id()));q.setLong(2,observation);
            try (var rows=q.executeQuery()) {
                if (!rows.next()) throw new NoSuchElementException();
                if (!rows.getString(1).equals("HF_DATASET")) return List.of();
                var snapshot=HistoryDatabase.JSON.readTree(rows.getString(2));
                var fields=snapshot.path("fields");
                String revision=fields.path("sha").asText();
                if (revision.isBlank()) return List.of();
                return List.of(new DataPlatforms.Target(DataPlatforms.HUB,fields.path("_id").asText(),
                        snapshot.path("path").asText(),revision,""));
            }
        }
    }

    /** 数据集使用末期快照的具体 Zenodo 记录，多个版本同时出现时保留选择。 */
    private static List<DataPlatforms.Target> targets(Connection c,RelationSources.Node owner) throws SQLException,IOException {
        if (owner.kind().equals("candidate")) {
            var targets=new LinkedHashSet<DataPlatforms.Target>();
            try (var q=c.prepareStatement("""
                    SELECT DISTINCT m.metadata::text FROM metadata_snapshot m JOIN period_snapshot p USING(g,s,n)
                    WHERE m.g=? AND p.p=(SELECT max(o.p) FROM observation_period o WHERE (o.g,o.s)=(m.g,m.s))
                    ORDER BY 1 LIMIT 50
                    """)) {
                q.setLong(1,Long.parseLong(owner.id()));
                try (var rows=q.executeQuery()) {
                    while (rows.next()) {
                        var item=HistoryDatabase.JSON.readValue(rows.getString(1),DatasetCandidate.class);
                        targets.add(candidateTarget(item,""));
                    }
                }
            }
            if (targets.isEmpty()) throw new NoSuchElementException();
            return List.copyOf(targets);
        }
        try (var q=c.prepareStatement("SELECT source,stable_id,latest::text FROM resource_identity WHERE id=?")) {
            q.setLong(1,Long.parseLong(owner.id()));
            try (var rows=q.executeQuery()) {
                if (!rows.next()) throw new NoSuchElementException();
                boolean github=rows.getString(1).equals("GITHUB_REPOSITORY");
                var snapshot=HistoryDatabase.JSON.readTree(rows.getString(3));
                var fields=snapshot.path("fields");
                return List.of(new DataPlatforms.Target(github?DataPlatforms.GITHUB:DataPlatforms.HUB,
                        github?rows.getString(2):fields.path("_id").asText(""),snapshot.path("path").asText(),
                        github?"":fields.path("sha").asText(""),""));
            }
        }
    }

    private static DataPlatforms.Target candidateTarget(DatasetCandidate item,String snapshot) {
        return new DataPlatforms.Target(item.channel()==DatasetCandidate.Channel.ZENODO?DataPlatforms.ZENODO:DataPlatforms.DATACITE,
                item.recordId(),"","",item.doi(),snapshot,item.version());
    }

    private record Versions(AnalysisVersion aggregate,Map<UUID,AnalysisVersion> onPage) {}
    private record FileVersion(String platform,String id,String revision) {}

    /** 失败报告可查阅。只有完成或有限分析且文件与清单有平台校验时，才能归属某个版本。 */
    private static Versions reportVersions(Connection c,String owner,List<DataPlatforms.Target> targets,List<Summary> page)
            throws SQLException,IOException {
        var byFile=new HashMap<UUID,AnalysisVersion>();
        var manifests=new HashMap<UUID,FileVersion>();
        var visible=new HashSet<>(page.stream().map(Summary::fileId).toList());
        var aggregate=AnalysisVersion.NONE;
        try (var q=c.prepareStatement("""
                SELECT f.id,f.payload,f.inspection_id FROM data_file f WHERE f.owner_key=? AND EXISTS (
                    SELECT 1 FROM data_profile p WHERE (p.owner_key,p.file_id)=(f.owner_key,f.id)
                      AND p.status IN ('complete','limited'))
                """); var inspection=c.prepareStatement("""
                SELECT payload FROM data_inspection WHERE owner_key=? AND id=? AND kind='manifest'
                """)) {
            q.setString(1,owner);q.setFetchSize(100);inspection.setString(1,owner);
            try (var rows=q.executeQuery()) {
                while (rows.next()) {
                    var file=HistoryDatabase.JSON.readValue(rows.getString(2),DataFiles.Stored.class);
                    var manifest=rows.getObject(3,UUID.class);
                    var result=AnalysisVersion.UNKNOWN;
                    if (manifest!=null && file.verification().startsWith("平台校验通过（") && !file.revision().isBlank()) {
                        if (!manifests.containsKey(manifest)) manifests.put(manifest,fileVersion(inspection,manifest));
                        var observed=manifests.get(manifest);
                        if (observed!=null && file.revision().equals(observed.revision()))
                            result=compare(targets,observed,file.platform(),file.revision());
                    }
                    var id=rows.getObject(1,UUID.class);
                    if (visible.contains(id)) byFile.put(id,result);
                    if (result.ordinal()<aggregate.ordinal()) aggregate=result;
                }
            }
        }
        var summaries=new HashMap<UUID,AnalysisVersion>();
        for (var report:page) if (!"failed".equals(report.status()) && byFile.containsKey(report.fileId()))
            summaries.put(report.id(),byFile.get(report.fileId()));
        return new Versions(aggregate,Map.copyOf(summaries));
    }

    /** 原 HTTP 文本可能含 PostgreSQL JSONB 不允许的转义。按旧 TEXT 格式解码，不强制转换整份响应。 */
    private static FileVersion fileVersion(PreparedStatement query,UUID id) throws SQLException,IOException {
        query.setObject(2,id);
        try (var rows=query.executeQuery()) {
            if (!rows.next()) return null;
            var value=HistoryDatabase.JSON.readTree(rows.getString(1));
            return new FileVersion(value.at("/target/platform").asText(""),value.at("/target/id").asText(""),
                    value.path("revision").asText(""));
        }
    }

    /** GitHub 观察不带提交；Zenodo 匹配具体记录和已知标签；Hub 匹配内部仓库与提交。 */
    private static AnalysisVersion compare(List<DataPlatforms.Target> targets,FileVersion source,String platform,String revision) {
        if (source.id().isBlank() || !source.platform().equals(platform)) return AnalysisVersion.UNKNOWN;
        boolean comparable=false;
        for (var target:targets) {
            if (DataPlatforms.HUB.equals(target.platform()) && !target.revision().isBlank()) {
                comparable=true;
                if (platform.equals(target.platform()) && target.id().equals(source.id()) && revision.equals(target.revision()))
                    return AnalysisVersion.CURRENT;
            }
            if (DataPlatforms.ZENODO.equals(target.platform()) && DoiIdentity.isName(target.doi())) {
                comparable=true;
                String[] parts=revision.split(" · ",3);
                if (platform.equals(target.platform()) && target.id().equals(source.id()) && parts.length>=2
                        && parts[0].equals(target.id()) && DoiIdentity.same(target.doi(),parts[1])
                        && target.versionLabel().equals(parts.length==3?parts[2]:""))
                    return AnalysisVersion.CURRENT;
            }
        }
        return comparable?AnalysisVersion.OTHER:AnalysisVersion.UNKNOWN;
    }

    /** 固定 SQL 列投影来自本类，绑定值只传入预编译语句。 */
    private static List<Summary> summaries(Connection c,String owner,String table,String kind,String date,
                                            String status,String file,int page) throws SQLException {
        var entries=new ArrayList<Summary>();
        try (var q=c.prepareStatement("SELECT id,"+kind+","+date+","+status+","+file+" FROM "+table
                +" WHERE owner_key=? ORDER BY "+date+" DESC,id LIMIT 10 OFFSET ?")) {
            q.setString(1,owner); q.setLong(2,page*10L);
            try (var rows=q.executeQuery()) {
                while (rows.next()) entries.add(new Summary(rows.getObject(1,UUID.class),rows.getString(2),
                        rows.getTimestamp(3).toInstant().toString(),rows.getString(4),rows.getObject(5,UUID.class)));
            }
        }
        return List.copyOf(entries);
    }

    /** 固定模型检查且低版本可在各自旧模块继续工作。 */
    private Connection connection(boolean read) throws SQLException {
        var c=DatabaseCommand.connect(env);
        try {
            c.setReadOnly(read);
            if (read) c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            new HistoryDatabase(c,env.getOrDefault("RADAR_DB_SCHEMA","research_radar"));
            try (var sql=c.createStatement()) {
                sql.execute("SET LOCAL lock_timeout='3s'");
                sql.execute("SET LOCAL statement_timeout='30s'");
                try (var rows=sql.executeQuery("SELECT format_version FROM migration_state WHERE singleton")) {
                    if (!rows.next() || rows.getInt(1)<8 || rows.getInt(1)>HistoryDatabase.MODEL_VERSION)
                        throw new SQLException("数据分析需要模型 8","P0047");
                }
            }
            return c;
        } catch (SQLException | RuntimeException failure) { c.close(); throw failure; }
    }

    /** 按资源键和事件号读取，不能把其他资源的清单用于当前文件。 */
    JsonNode inspection(String owner,UUID id) throws SQLException,IOException { return detail(owner,id,"data_inspection"); }
    JsonNode report(String owner,UUID id) throws SQLException,IOException { return detail(owner,id,"data_profile"); }

    private JsonNode detail(String owner,UUID id,String table) throws SQLException,IOException {
        try (var c=connection(true); var q=c.prepareStatement("SELECT payload FROM "+table+" WHERE owner_key=? AND id=?")) {
            q.setString(1,owner); q.setObject(2,id);
            try (var rows=q.executeQuery()) {
                if (!rows.next()) throw new NoSuchElementException();
                return HistoryDatabase.JSON.readTree(rows.getString(1));
            }
        }
    }

    FileRef file(String owner,UUID id) throws SQLException,IOException {
        try (var c=connection(true); var q=c.prepareStatement("""
                SELECT created_at,sha256,payload,inspection_id FROM data_file WHERE owner_key=? AND id=?
                """)) {
            q.setString(1,owner); q.setObject(2,id);
            try (var rows=q.executeQuery()) {
                if (!rows.next()) throw new NoSuchElementException();
                var stored=HistoryDatabase.JSON.readValue(rows.getString(3),DataFiles.Stored.class);
                if (!stored.sha256().equals(rows.getString(2))) throw new IOException("缓存登记哈希冲突");
                return new FileRef(id,rows.getObject(4,UUID.class),rows.getTimestamp(1).toInstant().toString(),stored);
            }
        }
    }

    /** 保存结构化证据原文，TEXT 保留响应转义及空字符的 JSON 表示。 */
    void inspection(String owner,UUID id,String kind,Instant at,Object payload) throws SQLException,IOException {
        try (var c=connection(false); var q=c.prepareStatement("INSERT INTO data_inspection VALUES(?,?,?,?,?)")) {
            q.setObject(1,id); q.setString(2,owner); q.setString(3,kind); q.setTimestamp(4,Timestamp.from(at));
            q.setString(5,HistoryDatabase.JSON.writeValueAsString(payload)); q.executeUpdate(); c.commit();
        }
    }

    void file(String owner,UUID id,UUID inspection,Instant at,DataFiles.Stored file) throws SQLException,IOException {
        try (var c=connection(false); var q=c.prepareStatement("INSERT INTO data_file VALUES(?,?,?,?,?,?)")) {
            q.setObject(1,id); q.setString(2,owner); q.setObject(3,inspection); q.setTimestamp(4,Timestamp.from(at));
            q.setString(5,file.sha256()); q.setString(6,HistoryDatabase.JSON.writeValueAsString(file)); q.executeUpdate(); c.commit();
        }
    }

    void report(String owner,UUID id,UUID file,Instant start,Instant end,JsonNode result) throws SQLException,IOException {
        try (var c=connection(false); var q=c.prepareStatement("INSERT INTO data_profile VALUES(?,?,?,?,?,?,?)")) {
            q.setObject(1,id); q.setString(2,owner); q.setObject(3,file); q.setTimestamp(4,Timestamp.from(start));
            q.setTimestamp(5,Timestamp.from(end)); q.setString(6,result.path("analysis").path("status").asText());
            q.setString(7,HistoryDatabase.JSON.writeValueAsString(result)); q.executeUpdate(); c.commit();
        }
    }
}
