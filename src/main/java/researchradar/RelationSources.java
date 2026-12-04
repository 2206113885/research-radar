/* 关联模块的本机证据读取。只投影已有表，保留对应的版本、页和观察主键。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.sql.*;
import java.util.*;

/** 同一 JDBC 快照内查阅三类详情并解析外部目标。 */
final class RelationSources {
    /** Web 路径键可往返数据库身份。无版本的论文只用于导航目标。 */
    record Node(String kind,String id,Integer version) {
        String key() { return kind + ":" + id + (version == null ? "" : ":" + version); }
        String href() {
            return switch (kind) {
                case "paper" -> version == null ? "/papers?base=" + MetadataHttpClient.encodeParameter(id)
                        : "/papers/" + id.replace('/','~') + "/" + version;
                case "candidate" -> "/candidates/" + id;
                case "resource" -> "/resources/" + id;
                default -> throw new IllegalArgumentException("关联节点种类无效");
            };
        }
        /** 路径中的 tilde 沿用已有论文详情的旧式编号表示。 */
        static Node requested(String kind,String key,int version) {
            if (kind.equals("paper") && key.indexOf('/')<0)
                return new Node(kind,WebFullTextController.identity(key,version),version);
            if ((kind.equals("candidate") || kind.equals("resource")) && version==0 && key.matches("0|[1-9][0-9]{0,18}")) {
                Long.parseLong(key);
                return new Node(kind,key,null);
            }
            throw new WebCandidateQuery.InvalidParameter("关联来源身份无效");
        }
        /** 由库内固定来源键恢复导航信息。 */
        static Node stored(String key) {
            var parts=key.split(":");
            return new Node(parts[0],parts[1],parts.length==3 ? Integer.valueOf(parts[2]) : null);
        }
    }

    /** 本地目标的身份与显示信息。旧 GitHub 路径只提供待核对数字 ID。 */
    record Target(Node node,String href,String stableId,boolean formerPath,boolean benchmark) {
        Target(Node node,String stableId,boolean formerPath,boolean benchmark) {
            this(node,node.href(),stableId,formerPath,benchmark);
        }
    }

    /** 某个详情页的证据输入。识别入边时使用真实别名，联网补充时只使用单一官方标识。 */
    record Source(List<RelationEvidence> evidence,Set<RelationIdentity> aliases,RelationIdentity official,String stableId,boolean benchmark) {}

    private final Connection connection;
    RelationSources(Connection connection) { this.connection=connection; }

    /** 读取固定详情身份，保护模型中记录的版本和观察范围。 */
    Source read(Node node,boolean extract) throws SQLException,IOException {
        return switch (node.kind()) {
            case "paper" -> paper(node,extract);
            case "candidate" -> candidate(node,extract);
            case "resource" -> resource(node,extract);
            default -> throw new NoSuchElementException();
        };
    }

    /** 摘要和每张物理页独立扫描。页 SQL 通过复合键只读取同版同哈希的已存文字。 */
    private Source paper(Node node,boolean extract) throws SQLException,IOException {
        var edges = new LinkedHashSet<RelationEvidence>();
        Set<RelationIdentity> aliases=new LinkedHashSet<>();
        var identity=RelationIdentity.parse(node.id(),RelationIdentity.Kind.ARXIV);
        aliases.add(identity);
        aliases.add(new RelationIdentity(identity.kind(),identity.value(),node.version()));
        try (var q=connection.prepareStatement("SELECT metadata::text FROM paper_version WHERE base_id=? AND version=?")) {
            q.setString(1,node.id()); q.setInt(2,node.version());
            try (var r=q.executeQuery()) {
                if (!r.next()) throw new NoSuchElementException();
                String metadata=r.getString(1);
                var paper=HistoryDatabase.JSON.readValue(metadata,ArxivPaper.class);
                if (!node.id().equals(paper.baseId()) || node.version()!=paper.version()) throw new IOException("论文身份与快照冲突");
                add(aliases,paper.doi(),RelationIdentity.Kind.DOI);
                if (extract) {
                    var origin=new RelationEvidence.Origin("paper_version:" + node.key(),RelationEvidence.hash(metadata),null,null);
                    RelationEvidence.declare(edges,RelationEvidence.Type.SAME_DOI,"doi",paper.doi(),RelationIdentity.Kind.DOI,origin.field("/doi"));
                    RelationEvidence.mentions(edges,RelationEvidence.Type.MENTION,paper.summary(),origin.field("/summary"));
                }
            }
        }
        if (extract) try (var q=connection.prepareStatement("""
                SELECT p.sha256,p.page,p.body FROM paper_text_page p JOIN paper_fulltext f USING(base_id,version,sha256)
                WHERE p.base_id=? AND p.version=? ORDER BY p.page
                """)) {
            q.setString(1,node.id()); q.setInt(2,node.version());
            try (var r=q.executeQuery()) {
                while (r.next()) RelationEvidence.mentions(edges,RelationEvidence.Type.MENTION,r.getString(3),
                        new RelationEvidence.Origin("paper_text_page:" + node.key(),node.key(),r.getString(1),r.getInt(2)));
            }
        }
        return new Source(List.copyOf(edges),Set.copyOf(aliases),new RelationIdentity(identity.kind(),identity.value(),node.version()),null,false);
    }

    /** 数据集末期引用的快照可跨渠道。概念 DOI 始终只是一条有向边。 */
    private Source candidate(Node node,boolean extract) throws SQLException,IOException {
        var edges=new LinkedHashSet<RelationEvidence>();
        Set<RelationIdentity> aliases=new LinkedHashSet<>();
        try (var group=connection.prepareStatement("SELECT 1 FROM candidate_group WHERE g=?")) {
            group.setLong(1,Long.parseLong(node.id()));
            try (var r=group.executeQuery()) { if (!r.next()) throw new NoSuchElementException(); }
        }
        try (var q=connection.prepareStatement("""
                SELECT m.s,m.n,m.metadata::text FROM metadata_snapshot m JOIN period_snapshot p USING(g,s,n)
                WHERE m.g=? AND p.p=(SELECT max(o.p) FROM observation_period o WHERE (o.g,o.s)=(m.g,m.s))
                ORDER BY m.s,m.n
                """)) {
            q.setLong(1,Long.parseLong(node.id()));
            try (var r=q.executeQuery()) {
                while (r.next()) {
                    var record=HistoryDatabase.JSON.readValue(r.getString(3),DatasetCandidate.class);
                    add(aliases,record.doi(),RelationIdentity.Kind.DOI);
                    if (!extract) continue;
                    var origin=new RelationEvidence.Origin(record.channel().label + ":" + record.recordId(),
                            node.key() + "/" + r.getInt(1) + "/" + r.getInt(2),null,null);
                    RelationEvidence.declare(edges,RelationEvidence.Type.SAME_DOI,"doi",record.doi(),RelationIdentity.Kind.DOI,origin.field("/doi"));
                    if (!DoiIdentity.same(record.doi(),record.conceptDoi()))
                        RelationEvidence.declare(edges,RelationEvidence.Type.VERSION,"IsVersionOf",record.conceptDoi(),
                                RelationIdentity.Kind.DOI,origin.field("/conceptDoi"));
                    for (int i=0;i<record.relations().size();i++) {
                        var relation=record.relations().get(i);
                        RelationEvidence.declare(edges,RelationEvidence.Type.VERSION,relation.type(),relation.doi(),
                                RelationIdentity.Kind.DOI,origin.field("/relations/" + i));
                    }
                    for (int i=0;i<record.descriptions().size();i++)
                        RelationEvidence.mentions(edges,RelationEvidence.Type.MENTION,record.descriptions().get(i),
                                origin.field("/descriptions/" + i));
                }
            }
        }
        return new Source(List.copyOf(edges),Set.copyOf(aliases),aliases.size()==1 ? aliases.iterator().next() : null,null,false);
    }

    /** 仓库数值 ID、当前路径与观察序号在同一快照读取。 */
    private Source resource(Node node,boolean extract) throws SQLException,IOException {
        try (var q=connection.prepareStatement("""
                SELECT i.source,i.stable_id,o.seq,o.snapshot::text FROM resource_identity i
                JOIN LATERAL (SELECT seq,snapshot FROM resource_observation WHERE resource_id=i.id ORDER BY seq DESC LIMIT 1) o ON true
                WHERE i.id=?
                """)) {
            q.setLong(1,Long.parseLong(node.id()));
            try (var r=q.executeQuery()) {
                if (!r.next()) throw new NoSuchElementException();
                boolean hub=r.getString(1).equals("HF_DATASET");
                var fields=HistoryDatabase.JSON.readTree(r.getString(4)).path("fields");
                var path=RelationIdentity.parse(fields.path(hub ? "id" : "full_name").asText(""),
                        hub ? RelationIdentity.Kind.HUB : RelationIdentity.Kind.GITHUB);
                if (path==null) throw new IOException("仓库快照路径无效");
                var edges=new LinkedHashSet<RelationEvidence>();
                if (extract) RelationEvidence.repository(edges,fields,hub,
                        new RelationEvidence.Origin(r.getString(1),node.key() + "/observation/" + r.getLong(3),null,null));
                return new Source(List.copyOf(edges),Set.of(path),path,
                        hub ? fields.path("_id").asText("") : r.getString(2),benchmark(fields));
            }
        }
    }

    /** Benchmark 展示依据来自明确标签，标题和主题相似度不参与关系核验。 */
    private static boolean benchmark(JsonNode fields) {
        for (String group : List.of("tags","topics")) for (var tag : fields.path(group)) {
            if (Set.of("benchmark","benchmarks","benchmarking","swe-bench","task_categories:benchmarking")
                    .contains(tag.asText("").toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    /** 为 DOI 和 arXiv 建立精确查找；GitHub 同时查旧路径，必须按数字 ID 裁决。 */
    List<Target> resolve(RelationIdentity id) throws SQLException,IOException {
        if (id==null) return List.of();
        return switch (id.kind()) {
            case DOI -> doi(id);
            case ARXIV -> arxiv(id);
            case GITHUB,HUB -> repositories(id);
        };
    }

    /** 数据集只使用自身 DOI。论文 DOI 存在于某版本，导航保留基础身份。 */
    private List<Target> doi(RelationIdentity id) throws SQLException {
        var result=new ArrayList<Target>();
        String fold="translate(%s,'ABCDEFGHIJKLMNOPQRSTUVWXYZ','abcdefghijklmnopqrstuvwxyz')";
        String groups = """
                SELECT DISTINCT m.g FROM metadata_snapshot m JOIN period_snapshot p USING(g,s,n)
                WHERE p.p=(SELECT max(o.p) FROM observation_period o WHERE (o.g,o.s)=(m.g,m.s)) AND
                """ + fold.formatted("m.metadata->>'doi'") + "=? ORDER BY m.g LIMIT 3";
        try (var q=connection.prepareStatement(groups)) {
            q.setString(1,id.value());
            try (var r=q.executeQuery()) {
                while (r.next()) result.add(new Target(new Node("candidate",r.getString(1),null),"",false,false));
            }
        }
        try (var q=connection.prepareStatement("SELECT DISTINCT base_id FROM paper_version WHERE "
                + fold.formatted("metadata->>'doi'") + "=? ORDER BY base_id LIMIT 3")) {
            q.setString(1,id.value());
            try (var r=q.executeQuery()) {
                while (r.next()) result.add(new Target(new Node("paper",r.getString(1),null),"",false,false));
            }
        }
        return List.copyOf(result);
    }

    /** 无版本查询只读取基础身份，不通过 max(version) 替用户确认证据版本。 */
    private List<Target> arxiv(RelationIdentity id) throws SQLException {
        var result=new ArrayList<Target>();
        String sql=id.version()==null ? "SELECT base_id FROM paper WHERE lower(base_id COLLATE \"C\")=? LIMIT 3"
                : "SELECT base_id FROM paper_version WHERE lower(base_id COLLATE \"C\")=? AND version=? LIMIT 3";
        try (var q=connection.prepareStatement(sql)) {
            q.setString(1,id.value()); if (id.version()!=null) q.setInt(2,id.version());
            try (var r=q.executeQuery()) {
                while (r.next()) result.add(new Target(new Node("paper",r.getString(1),id.version()),"",false,false));
            }
        }
        return List.copyOf(result);
    }

    /** 同一路径如曾属于多个数字仓库，保留冲突。旧路径命中也需要官方数字身份。 */
    private List<Target> repositories(RelationIdentity id) throws SQLException,IOException {
        boolean git=id.kind()==RelationIdentity.Kind.GITHUB;
        var result=new ArrayList<Target>();
        String match=git ? """
                lower(i.latest->>'path' COLLATE "C")=? OR EXISTS(
                  SELECT 1 FROM resource_observation o WHERE o.resource_id=i.id
                    AND lower(o.snapshot->>'path' COLLATE "C")=?)
                """ : "i.stable_id=?";
        try (var q=connection.prepareStatement("SELECT id,stable_id,latest::text FROM resource_identity i WHERE source=? AND ("
                + match + ") ORDER BY id LIMIT 3")) {
            q.setString(1,git ? "GITHUB_REPOSITORY" : "HF_DATASET"); q.setString(2,id.value());
            if (git) q.setString(3,id.value());
            try (var r=q.executeQuery()) {
                while (r.next()) {
                    var data=HistoryDatabase.JSON.readTree(r.getString(3)).path("fields");
                    var current=RelationIdentity.parse(data.path(git ? "full_name" : "id").asText(""),id.kind());
                    result.add(new Target(new Node("resource",r.getString(1),null),git?r.getString(2):data.path("_id").asText(""),
                            !id.equals(current),benchmark(data)));
                }
            }
        }
        return List.copyOf(result);
    }

    /** 仅接纳可规范化的别名。 */
    private static void add(Set<RelationIdentity> aliases,String value,RelationIdentity.Kind kind) {
        var id=RelationIdentity.parse(value,kind);
        if (id!=null) aliases.add(id);
    }
}
