/* 科研证据只读仓库。全部材料来自同一 PostgreSQL 快照和明确选择，禁止读取缓存文件或访问远端。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.sql.*;
import java.util.*;
import static researchradar.ResearchEvidence.*;

/** 将现有记录转换成可逐项选择的研究材料。历史键独立于供浏览的近期目录。 */
final class ResearchEvidenceStore {
    private static final int RECENT=20;
    private static final String EXCERPT="文字字段为有界摘录，平台声明和外部文字需要人工核对。";
    private final ResearchOpportunityStore store;

    ResearchEvidenceStore(ResearchOpportunityStore store) { this.store=store; }

    /** 元数据独立选择；可选证据包含本机关系及研究者主动加入的文献条目。 */
    record Catalog(List<Option> versions,List<Option> options,String recommendedVersion,List<String> recommended,
                   List<String> incompatible,String notice) {}
    private record Material(List<Item> metadata,Map<String,Item> options) {}
    private record Binding(String inspection,ManifestData manifest) {}

    Catalog catalog(RelationSources.Node node) throws SQLException,IOException {
        return catalog(node,"","",List.of());
    }

    /** 查看任意已登记证据；只推荐能和选定元数据观察一起解释的记录。 */
    Catalog catalog(RelationSources.Node node,String version,String anchor,List<String> selections) throws SQLException,IOException {
        validate(version,selections);
        if (!anchor.isEmpty() && !anchor.matches("d"+UUID_KEY)) throw invalid("固定 EDA 报告标识无效");
        try (var c=store.open(true)) {
            var binding=anchor.isEmpty()?null:binding(c,node,anchor);
            var keys=new LinkedHashSet<>(selections);
            if (!anchor.isEmpty()) keys.add(anchor);
            if (binding!=null) keys.add("i"+binding.inspection());
            var material=read(c,node,version,keys,binding);
            var matched=material.metadata().stream().filter(m->binding!=null && metadataMatches(m,binding.manifest())).findFirst();
            String recommended=matched.map(m->m.option().key()).orElse(null);
            String notice=anchor.isEmpty()?"":!material.options().containsKey(anchor)?"找不到属于当前资源的可用 EDA 报告。":
                    binding==null?"该文件未绑定平台清单。请人工选择对应元数据并核对来源。":
                    recommended==null?"已定位固定清单。当前历史没有可自动核实的元数据版本，请核对后选择。":
                    !version.isEmpty()&&!version.equals(recommended)?"已找到报告对应的历史观察，请核对与当前元数据的版本关系。":
                    "已按固定文件及清单定位对应元数据。关联论文仍需核对其研究范围。";
            String current=version.isEmpty()?anchor.isEmpty()?material.metadata().getFirst().option().key():recommended:version;
            String origin=current==null?"":snapshotOrigin(node,current);
            var related=new LinkedHashSet<String>();
            for (var item:material.options().values()) if (item.option().type().equals("RELATION")
                    && origin.equals(item.option().version()) && item.value().path("relatedPaper").isTextual())
                related.add(item.value().path("relatedPaper").asText());
            var suggestions=new ArrayList<String>();
            var selected=material.metadata().stream().filter(m->m.option().key().equals(current)).findFirst();
            if (selected.isPresent()) {
                declaredPapers(selected.get()).stream().map(RelationSources.Node::key).forEach(related::add);
                if (binding!=null && metadataMatches(selected.get(),binding.manifest())
                        && material.options().containsKey("i"+binding.inspection()))
                    suggestions.add("i"+binding.inspection());
                if (anchor.isEmpty()) material.options().values().stream().filter(
                        item->item.option().type().equals("LOCAL_EDA") && fixedMatch(selected.get(),item))
                        .findFirst().ifPresent(item->suggestions.add(item.option().key()));
            }
            for (var item:material.options().values()) if (related.stream().anyMatch(paper->paper.equals(item.owner())
                    || item.owner().matches(java.util.regex.Pattern.quote(paper)+":[0-9]+")))
                if (suggestions.size()<4 && Set.of("PAPER_ABSTRACT","PAPER_ANALYSIS").contains(item.option().type()))
                    suggestions.add(item.option().key());
            var incompatible=selected.map(meta->selections.stream().filter(key->{
                var item=material.options().get(key);
                return item!=null && !compatible(meta,item);
            }).toList()).orElse(List.of());
            return new Catalog(material.metadata().stream().map(Item::option).toList(),
                    material.options().values().stream().map(Item::option).toList(),recommended,List.copyOf(suggestions),incompatible,notice);
        }
    }

    private static final String UUID_KEY="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";

    /** 约束请求规模及键语法，避免将格式无效的键当作空选择。 */
    private static void validate(String version,List<String> selections) {
        if (version.length()>42 || !version.isEmpty() && !version.matches("m[0-9]+(?:-[0-9]+)?"))
            throw invalid("元数据历史标识无效");
        if (selections.size()>MAX_SELECTED || Set.copyOf(selections).size()!=selections.size()
                || selections.stream().anyMatch(key->key.length()>80 || !key.matches(
                        "[dia]"+UUID_KEY+"|l"+UUID_KEY+":[0-9]{1,4}|p[a-zA-Z0-9.~_-]+v[1-9][0-9]{0,9}|r[1-9][0-9]{0,17}")))
            throw invalid("请选择至多十条不同的有效证据标识");
    }

    /** 找不到或不属于当前对象的证据使整个预览失败。选择顺序仍由研究者决定。 */
    Snapshot prepare(RelationSources.Node node,String version,List<String> selections) throws SQLException,IOException {
        validate(version,selections);
        try (var c=store.open(true)) {
            var material=read(c,node,version,Set.copyOf(selections),null);
            var metadata=material.metadata().stream().filter(m->m.option().key().equals(version)).findFirst()
                    .orElseThrow(NoSuchElementException::new);
            var chosen=new ArrayList<Item>();
            for (String key:selections) {
                var item=material.options().get(key);
                if (item==null) throw new NoSuchElementException();
                if (!compatible(metadata,item))
                    throw invalid("清单或 EDA 的来源及固定版本与所选元数据不一致");
                chosen.add(item);
            }
            return snapshot(node.key(),metadata,chosen);
        }
    }

    /** 目录预检与实际预览共用校验，候选版本未知的资料仍保留自己的证据说明。 */
    private static boolean compatible(Item metadata,Item item) {
        String revision=item.revisionKey();
        return revision==null || revision.startsWith("未绑定:") || fixedMatch(metadata,item)
                || revision.startsWith(DataPlatforms.GITHUB+":"+metadata.value().path("stableId").asText()+":");
    }

    /** 平台键保留完整记录标识，避免把带分隔符的 DOI 拆成两段。 */
    private static boolean fixedMatch(Item metadata,Item item) {
        String revision=item.revisionKey();
        if (revision==null || revision.startsWith("未绑定:")) return false;
        String platform=revision.substring(0,revision.indexOf(':'));
        String record=metadata.value().path("recordId").asText();
        var versioned=new ManifestData(platform,revision.startsWith(platform+":"+record+":")?record:"",
                item.option().version(),"",null,null);
        return metadataMatches(metadata,versioned);
    }

    /** GitHub 观察不带提交 SHA，只能由用户核对；Hub 匹配提交，DOI 平台匹配具体记录及已知版本字段。 */
    private static boolean metadataMatches(Item metadata,ManifestData manifest) {
        var value=metadata.value();
        if (manifest.platform().equals(DataPlatforms.HUB))
            return !manifest.revision().isBlank() && manifest.revision().equals(value.path("sha").asText());
        if (manifest.platform().equals(DataPlatforms.GITHUB)) return false;
        String platform=value.path("channel").asText().equals("ZENODO")?DataPlatforms.ZENODO:DataPlatforms.DATACITE;
        if (manifest.id().isBlank() || !platform.equals(manifest.platform()) || !value.path("recordId").asText().equals(manifest.id())) return false;
        String[] parts=manifest.revision().split(" · ",3);
        return parts.length==1 || DoiIdentity.same(parts[1],value.path("doi").asText()) &&
                (parts.length==3?parts[2]:"").equals(value.path("version").asText());
    }

    /** EDA 的清单由已登记文件的复合外键确定，不能拿同一资源的另一份清单代替。 */
    private static Binding binding(Connection c,RelationSources.Node node,String anchor) throws SQLException,IOException {
        try (var q=c.prepareStatement("""
                SELECT i.id,i.payload FROM data_profile p JOIN data_file f ON (p.owner_key,p.file_id)=(f.owner_key,f.id)
                JOIN data_inspection i ON (i.owner_key,i.id)=(f.owner_key,f.inspection_id)
                WHERE p.owner_key=? AND p.id=? AND p.status IN ('complete','limited') AND i.kind='manifest'
                """)) {
            q.setString(1,node.key()); q.setObject(2,UUID.fromString(anchor.substring(1)));
            try (var r=q.executeQuery()) {
                return r.next()?new Binding(r.getString(1),manifestData(r.getString(2))):null;
            }
        }
    }

    private static String snapshotOrigin(RelationSources.Node node,String version) {
        String key=version.substring(1);
        return node.kind().equals("candidate")?node.key()+"/"+key.replace('-','/'):node.key()+"/observation/"+key;
    }

    /** 固定 Hub 元数据明确声明的 arXiv 标识即为已登记线索。题名近似和其他版本的卡片不参与推荐。 */
    private static List<RelationSources.Node> declaredPapers(Item metadata) {
        if (!metadata.value().path("source").asText().equals("HF_DATASET")) return List.of();
        var papers=new LinkedHashSet<RelationSources.Node>();
        for (var tag:metadata.value().path("tags")) {
            if (!tag.asText().startsWith("arxiv:")) continue;
            var identity=RelationIdentity.parse(tag.asText(),RelationIdentity.Kind.ARXIV);
            if (identity!=null) papers.add(new RelationSources.Node("paper",identity.value(),identity.version()));
        }
        return List.copyOf(papers);
    }

    /** 只切分已校验的稳定键，由 JDBC 绑定数组，不拼接用户 SQL。 */
    private static Object[] ids(Set<String> keys,char type,java.util.function.Function<String,?> parse) {
        return keys.stream().filter(k->k.charAt(0)==type).map(k->parse.apply(k.substring(1))).distinct().toArray();
    }

    private record PaperKey(String id,int version) {
        String base() { return "paper:"+id; }
    }

    private static PaperKey paperKey(String key) {
        int split=key.lastIndexOf('v');
        var identity=RelationIdentity.parse(key.substring(0,split).replace('~','/')+key.substring(split),RelationIdentity.Kind.ARXIV);
        return identity==null?null:new PaperKey(identity.value(),identity.version());
    }

    /** 按报告 ID 取所属论文键。最终仍须通过当前资源的已登记关系校验，不能凭报告 ID 加入无关论文。 */
    private static Set<PaperKey> requestedPapers(Connection c,Set<String> keys) throws SQLException {
        var papers=new LinkedHashSet<PaperKey>();
        for (Object match:ids(keys,'p',ResearchEvidenceStore::paperKey)) if (match instanceof PaperKey paper) papers.add(paper);
        try (var q=c.prepareStatement("SELECT base_id,version FROM paper_analysis WHERE id=ANY(?) AND state='分析成功'")) {
            q.setArray(1,c.createArrayOf("uuid",ids(keys,'a',UUID::fromString)));
            try (var r=q.executeQuery()) { while (r.next()) papers.add(new PaperKey(r.getString(1),r.getInt(2))); }
        }
        return papers;
    }

    /** 构造关联查询的精确端点，包含固定论文版本的 DOI 和基础标识。 */
    private static RelationStore.Endpoints paperKeys(Connection c,Set<String> keys) throws SQLException {
        var sources=new LinkedHashSet<String>();
        var targets=new LinkedHashSet<String>();
        for (var paper:requestedPapers(c,keys)) {
            sources.add(paper.base()+":"+paper.version());
            targets.add(new RelationIdentity(RelationIdentity.Kind.ARXIV,paper.id(),null).key());
            targets.add(new RelationIdentity(RelationIdentity.Kind.ARXIV,paper.id(),paper.version()).key());
            try (var q=c.prepareStatement("SELECT metadata->>'doi' FROM paper_version WHERE base_id=? AND version=?")) {
                q.setString(1,paper.id()); q.setInt(2,paper.version());
                try (var r=q.executeQuery()) {
                    if (r.next()) {
                        var doi=RelationIdentity.parse(r.getString(1),RelationIdentity.Kind.DOI);
                        if (doi!=null) targets.add(doi.key());
                    }
                }
            }
        }
        return new RelationStore.Endpoints(sources.toArray(String[]::new),targets.toArray(String[]::new));
    }

    /** 关系核验状态复用现有仓库投影；原始上下文和工具请求明细不进入模型。 */
    private Material read(Connection c,RelationSources.Node node,String version,Set<String> keys,Binding binding) throws SQLException,IOException {
            var metadata=metadata(c,node,version,binding==null?null:binding.manifest());
            var options=new LinkedHashMap<String,Item>();
            data(c,node,options,keys);
            var active=version.isEmpty() && binding!=null
                    ? metadata.stream().filter(m->metadataMatches(m,binding.manifest())).findFirst()
                    : metadata.stream().filter(m->version.isEmpty() || m.option().key().equals(version)).findFirst();
            var papers=new LinkedHashSet<RelationSources.Node>();
            active.ifPresent(m->papers.addAll(declaredPapers(m)));
            String activeVersion=active.map(m->m.option().key()).orElse("");
            var origins=metadata.stream().filter(m->m.option().key().equals(activeVersion)
                    || binding!=null && metadataMatches(m,binding.manifest())).limit(2)
                    .map(m->snapshotOrigin(node,m.option().key())).toArray(String[]::new);
            for (var row:RelationStore.evidence(c,node,ids(keys,'r',Long::valueOf),origins,paperKeys(c,keys))) {
                var edge=row.edge();
                var evidence=edge.evidence();
                var origin=evidence.origin();
                var related=row.incoming()?RelationSources.Node.stored(edge.source()):row.target()==null?null:row.target().node();
                boolean localPaper=related!=null && related.kind().equals("paper") && row.state()!=RelationLookup.State.CONFLICT;
                var v=HistoryDatabase.JSON.createObjectNode().put("source",edge.source()).put("incoming",row.incoming())
                        .put("kind",evidence.type().name()).put("status",row.state().name())
                        .put("statement",excerpt(evidence.statement(),160))
                        .put("target",evidence.target()==null?null:evidence.target().key());
                if (row.verification()!=null) v.put("verificationRecord",row.verification().id().toString());
                if (localPaper) v.put("relatedPaper",related.key());
                add(options,new Item(new Option("r"+edge.id(),"RELATION",evidence.type().name()+" · "+v.path("target").asText("未知目标"),
                        origin.snapshot(),"目标可定位只说明身份；提及、引文、发布声明和关系核验保留独立语义。"),
                        edge.source(),origin.field(),"relation_edge:"+edge.id(),origin.pdfSha256(),
                        row.incoming()?"入边；原声明主体保持不变":"出边；保存当时的出处",v,null));
                if (localPaper) papers.add(related);
            }
            papers(c,papers,options,keys);
            literature(c,options,keys);
            return new Material(metadata,Collections.unmodifiableMap(options));
    }

    /** 资源以历史观察为锚点，数据集以具体来源快照为锚点。提交和仓库观察有各自的版本语义。 */
    private static List<Item> metadata(Connection c,RelationSources.Node node,String selectedVersion,ManifestData anchor)
            throws SQLException,IOException {
        boolean candidate=node.kind().equals("candidate");
        var list=new ArrayList<Item>();
        String sql=candidate?"""
                SELECT s||'-'||n,metadata::text FROM metadata_snapshot WHERE g=?
                ORDER BY (s||'-'||n=?) DESC,
                    COALESCE(metadata->>'channel'=? AND metadata->>'recordId'=? AND
                      (?='' OR lower(metadata->>'doi' COLLATE "C")=lower(? COLLATE "C")) AND
                      (?='' OR metadata->>'version'=?),false) DESC,n DESC,s LIMIT 22
                """:"""
                SELECT o.seq::text,o.snapshot::text,i.source FROM resource_observation o JOIN resource_identity i ON i.id=o.resource_id
                WHERE o.resource_id=? ORDER BY (o.seq::text=?) DESC,
                    COALESCE(o.snapshot#>>'{fields,sha}'=?,false) DESC,o.seq DESC LIMIT 22
                """;
        try (var q=c.prepareStatement(sql)) {
            q.setLong(1,Long.parseLong(node.id()));
            q.setString(2,selectedVersion.isEmpty()?"":selectedVersion.substring(1));
            if (candidate) {
                String[] revision=anchor==null?new String[0]:anchor.revision().split(" · ",3);
                q.setString(3,anchor==null?"":anchor.platform().equals(DataPlatforms.ZENODO)?"ZENODO":"DATACITE");
                q.setString(4,anchor==null?"":anchor.id());
                String doi=revision.length>1?revision[1]:"", label=revision.length>2?revision[2]:"";
                q.setString(5,doi); q.setString(6,doi); q.setString(7,label); q.setString(8,label);
            } else q.setString(3,anchor!=null && anchor.platform().equals(DataPlatforms.HUB)?anchor.revision():"");
            try (var r=q.executeQuery()) {
                while (r.next()) {
                    String key=r.getString(1);
                    var input=HistoryDatabase.JSON.readTree(r.getString(2));
                    var value=HistoryDatabase.JSON.createObjectNode();
                    String title, version;
                    if (candidate) {
                        title=input.path("titles").path(0).asText(node.key());
                        copy(input,value,"channel","recordId","version","doi","repository","publication");
                        value.put("title",excerpt(title,500)).put("description",excerpt(input.path("descriptions").path(0).asText(""),1800));
                        version="候选快照 "+key+" · "+input.path("channel").asText()+" "+input.path("recordId").asText();
                    } else {
                        title=input.path("path").asText(node.key());
                        var fields=input.path("fields");
                        copy(input,value,"stableId","path","created","modified");
                        value.put("source",r.getString(3)).put("description",excerpt(fields.path("description").asText(""),1800));
                        if (fields.path("sha").isTextual()) value.put("sha",fields.path("sha").asText());
                        var license=fields.path("license").path("spdx_id").asText(fields.path("cardData").path("license").asText(""));
                        if (!license.isBlank()) value.put("license",excerpt(license,160));
                        var tags=value.putArray("tags");
                        for (var tag:fields.path(r.getString(3).equals("HF_DATASET")?"tags":"topics"))
                            if (tag.isTextual() && tags.size()<15) tags.add(excerpt(tag.textValue(),100));
                        version="仓库观察 "+key+(value.has("sha")?" · "+value.path("sha").asText():"");
                    }
                    var option=new Option("m"+key,"METADATA",excerpt(title,500),version,EXCERPT
                            +" 缺少许可时许可未知；仓库观察时间不表示文件 revision。");
                    list.add(new Item(option,node.key(),candidate?"候选元数据":"仓库元数据",
                            (candidate?"metadata_snapshot:":"resource_observation:")+node.id()+"/"+key,null,"单个入库元数据快照",value,null));
                }
            }
        }
        if (list.isEmpty()) throw new NoSuchElementException();
        return List.copyOf(list);
    }

    /** 文件统计同时核验报告内文件引用、登记行哈希及关联的清单修订。 */
    private static void data(Connection c,RelationSources.Node node,Map<String,Item> result,Set<String> keys) throws SQLException,IOException {
        try (var q=c.prepareStatement("""
                SELECT id,kind,payload FROM data_inspection WHERE owner_key=?
                ORDER BY (id=ANY(?)) DESC,created_at DESC,id LIMIT ?
                """)) {
            q.setString(1,node.key());
            q.setArray(2,c.createArrayOf("uuid",ids(keys,'i',UUID::fromString))); q.setInt(3,RECENT+keys.size());
            try (var r=q.executeQuery()) {
                while (r.next()) {
                    String key=r.getString(1);
                    if (r.getString(2).equals("manifest")) manifest(node,key,r.getString(3),result);
                    else viewer(node,key,r.getString(3),result);
                }
            }
        }
        try (var q=c.prepareStatement("""
                SELECT p.id,p.file_id,p.payload,f.sha256,f.payload,i.payload
                FROM data_profile p JOIN data_file f ON (p.owner_key,p.file_id)=(f.owner_key,f.id)
                LEFT JOIN data_inspection i ON (i.owner_key,i.id)=(f.owner_key,f.inspection_id)
                WHERE p.owner_key=? AND p.status IN ('complete','limited')
                ORDER BY (p.id=ANY(?)) DESC,p.finished_at DESC,p.id LIMIT ?
                """)) {
            q.setString(1,node.key());
            q.setArray(2,c.createArrayOf("uuid",ids(keys,'d',UUID::fromString))); q.setInt(3,RECENT+keys.size());
            try (var r=q.executeQuery()) {
                while (r.next()) {
                    String id=r.getString(1),sha=r.getString(4);
                    var report=HistoryDatabase.JSON.readTree(r.getString(3));
                    var file=HistoryDatabase.JSON.readValue(r.getString(5),DataFiles.Stored.class);
                    if (!node.key().equals(report.path("resource").asText()) || !id.equals(report.path("id").asText())
                            || !r.getString(2).equals(report.at("/file/id").asText()) || !sha.equals(file.sha256())
                            || !file.equals(HistoryDatabase.JSON.treeToValue(report.at("/file/data"),DataFiles.Stored.class)))
                        throw new IOException("EDA 文件与登记证据冲突");
                    var manifest=r.getString(6)==null?null:manifestData(r.getString(6));
                    if (manifest!=null && (!manifest.revision().equals(file.revision())
                            || !manifest.platform().equals(file.platform())))
                        throw new IOException("EDA 文件与清单修订冲突");
                    var analysis=report.path("analysis");
                    var value=profile(analysis).put("file",excerpt(file.name(),500)).put("fileId",r.getString(2))
                            .put("license",file.license()).put("verification",file.verification());
                    var range=analysis.path("status").asText().equals("complete")?"完整文件":"有限顺序前缀，分布仅适用于已读取行";
                    String revision=manifest==null?UNBOUND:file.revision();
                    String limit=range+"。行、不同标识、列表元素与独立研究单位分别解释；缺少统计为未知。"
                            +(file.acquisition().equals("manual")?" 手工导入，须核对来源和传输许可。":"")
                            +(file.license().isBlank()?" 使用或传输许可未确认。":" 平台许可证声明须人工核对。");
                    add(result,new Item(new Option("d"+id,"LOCAL_EDA",value.path("file").asText(),revision,limit),
                            node.key(),"analysis.columns/rows", "data_profile:"+id,sha,range,value,
                            manifest==null?"未绑定:"+r.getString(2):manifest.key()));
                }
            }
        }
    }

    /** 本模块只需要清单的语义投影。早期登记可能省略 HTTP 证据中的可选失败诊断。 */
    private record ManifestData(String platform,String id,String revision,String license,JsonNode files,JsonNode limits) {
        String key() { return platform+":"+id+":"+revision; }
    }

    private static ManifestData manifestData(String raw) throws IOException {
        var node=HistoryDatabase.JSON.readTree(raw);
        var target=node.path("target");
        String platform=target.path("platform").asText(""),id=target.path("id").asText("");
        if (platform.isBlank() || id.isBlank() || !node.path("files").isArray() || !node.path("limits").isArray())
            throw new IOException("清单身份或结构缺失");
        return new ManifestData(platform,id,node.path("revision").asText(""),node.path("license").asText(""),
                node.path("files"),node.path("limits"));
    }

    /** 清单只发送结构和有限路径，平台响应原文可能拼有任意资料。 */
    private static void manifest(RelationSources.Node node,String id,String raw,Map<String,Item> out) throws IOException {
        var m=manifestData(raw);
        if (m.revision().isBlank()) return;
        var value=HistoryDatabase.JSON.createObjectNode().put("platform",m.platform()).put("recordId",m.id())
                .put("license",excerpt(m.license(),160)).put("listedEntries",m.files().size());
        var paths=value.putArray("files");
        for (var f:m.files()) {
            if (!f.path("format").isTextual() || paths.size()>=25) continue;
            var row=paths.addObject().put("path",excerpt(f.path("path").asText(),500))
                    .put("type",excerpt(f.path("type").asText(),80)).put("format",excerpt(f.path("format").asText(),80));
            counts(f,row,"bytes");
        }
        add(out,new Item(new Option("i"+id,"MANIFEST","文件清单 · "+m.platform(),m.revision(),
                "平台清单，至多展示 25 个受支持格式的条目。容量和许可为平台声明。"),
                node.key(),"files/limits","data_inspection:"+id,null,
                m.limits().isEmpty()?"已登记的平台范围":"平台有限范围，详情见原清单",value,m.key()));
    }

    /** Viewer 平台缓存独立于仓库 revision。只读取结构及规模，忽略 rows、样例与类别值。 */
    private static void viewer(RelationSources.Node node,String id,String raw,Map<String,Item> out) throws IOException {
        var v=HistoryDatabase.JSON.readTree(raw);
        String repository=v.path("repository").asText("");
        var value=HistoryDatabase.JSON.createObjectNode().put("repository",repository)
                .put("config",excerpt(v.path("config").asText(""),160)).put("split",excerpt(v.path("split").asText(""),160));
        var sources=value.putArray("summaries");
        for (var event:v.path("evidence")) {
            String endpoint=URI.create(event.path("uri").asText()).getPath();
            if (event.path("httpStatus").asInt()!=200 || !Set.of("/size","/statistics","/rows","/splits").contains(endpoint)) continue;
            var json=HistoryDatabase.JSON.readTree(event.path("body").asText(""));
            if (json==null || !json.isObject()) continue;
            var summary=sources.addObject().put("endpoint",endpoint);
            if (json.path("partial").isBoolean()) summary.set("partial",json.get("partial"));
            counts(json,summary,"num_rows","num_examples","num_rows_total");
            var features=summary.putArray("fields");
            for (var field:json.path("features")) {
                if (features.size()>=40) break;
                features.addObject().put("name",excerpt(field.path("name").asText(""),160))
                        .put("type",excerpt(field.at("/type/dtype").asText(""),100));
            }
            if (endpoint.equals("/statistics")) {
                var columns=summary.putArray("columnCounts");
                for (var column:json.path("statistics")) {
                    if (columns.size()>=40) break;
                    var counts=columns.addObject().put("name",excerpt(column.path("column_name").asText(""),160))
                            .put("type",excerpt(column.path("column_type").asText(""),100));
                    counts(column.path("column_statistics"),counts,"nan_count","n_unique","no_label_count");
                }
            }
            var splits=summary.putArray("sizes");
            var totals=json.at("/size/dataset");
            if (totals.isObject()) counts(totals,summary.putObject("dataset"),"num_rows","num_columns","num_bytes_original_files");
            for (var split:json.at("/size/splits")) {
                if (splits.size()>=20) break;
                var size=splits.addObject().put("config",excerpt(split.path("config").asText(),160))
                        .put("split",excerpt(split.path("split").asText(),160));
                counts(split,size,"num_rows","num_columns");
            }
        }
        add(out,new Item(new Option("i"+id,"VIEWER","Dataset Viewer · "+repository,"平台缓存 "+v.path("fetchedAt").asText(""),
                "Viewer 平台投影无法绑定具体仓库 revision。缺少数值为未知。"),
                node.key(),"size/features/partial","data_inspection:"+id,null,"平台缓存；无本地采样值",value,null));
    }

    /** 平台规模只接收非负整数与显式未知，拒绝伪装成统计的任意文本或对象。 */
    private static void counts(JsonNode input,ObjectNode output,String... keys) {
        for (String key:keys) {
            var value=input.path(key);
            if (value.isNull() || value.isIntegralNumber() && value.canConvertToLong() && value.asLong()>=0)
                output.set(key,value);
        }
    }

    /** 仅从当前资源的关联边扩展实际论文版本；裸身份允许研究者明确选择版本。 */
    private static void papers(Connection c,Set<RelationSources.Node> candidates,Map<String,Item> out,Set<String> keys)
            throws SQLException,IOException {
        var seen=new HashSet<String>();
        var requested=requestedPapers(c,keys);
        for (var paper:candidates) try (var q=c.prepareStatement("""
                SELECT version,metadata::text FROM paper_version WHERE base_id=? AND (?=0 OR version=?)
                ORDER BY (version=ANY(?)) DESC,version DESC LIMIT ?
                """)) {
            int version=paper.version()==null?0:paper.version();
            q.setString(1,paper.id()); q.setInt(2,version); q.setInt(3,version);
            var exact=requested.stream().filter(p->p.id().equals(paper.id())).map(PaperKey::version).distinct().toArray();
            q.setArray(4,c.createArrayOf("int4",exact)); q.setInt(5,5+exact.length);
            try (var r=q.executeQuery()) {
                while (r.next()) {
                    if (seen.size()>=15 && !requested.contains(new PaperKey(paper.id(),r.getInt(1)))) continue;
                    String raw=r.getString(2);
                    var p=HistoryDatabase.JSON.readValue(raw,ArxivPaper.class);
                    if (!p.baseId().equals(paper.id()) || p.version()!=r.getInt(1)) throw new IOException("论文证据身份冲突");
                    String id=p.baseId()+"v"+p.version();
                    if (!seen.add(id)) continue;
                    String owner="paper:"+p.baseId()+":"+p.version();
                    var value=HistoryDatabase.JSON.createObjectNode().put("title",excerpt(p.title(),500)).put("published",p.published())
                            .put("doi",p.doi()).put("summary",excerpt(p.summary(),2200)).put("metadataHash",Fingerprints.hex(raw));
                    value.set("authors",HistoryDatabase.JSON.valueToTree(p.authors().stream().limit(12).toList()));
                    add(out,new Item(new Option("p"+id.replace('/','~'),"PAPER_ABSTRACT",excerpt(p.title(),500),id,
                            EXCERPT+" 摘要来自作者，相关关系须独立确认。"),
                            owner,"summary/authors","paper_version:"+id,null,"所选版本摘要",value,null));
                    analyses(c,p,owner,id,out,keys);
                }
            }
        }
    }

    /** 保留原分析的引文状态，只摘录单条判断和它带的引文，整个分析输入与 PDF 页不发送。 */
    private static void analyses(Connection c,ArxivPaper paper,String owner,String version,Map<String,Item> out,Set<String> keys)
            throws SQLException,IOException {
        try (var q=c.prepareStatement("""
                SELECT id,pdf,input_hash,input_text,claims::text,mode FROM paper_analysis
                WHERE base_id=? AND version=? AND state='分析成功' ORDER BY (id=ANY(?)) DESC,ended DESC,id LIMIT ?
                """)) {
            q.setString(1,paper.baseId()); q.setInt(2,paper.version());
            var exact=ids(keys,'a',UUID::fromString);
            q.setArray(3,c.createArrayOf("uuid",exact)); q.setInt(4,3+exact.length);
            try (var r=q.executeQuery()) {
                while (r.next()) {
                    String raw=r.getString(4),hash=r.getString(3),pdf=r.getString(2);
                    var input=HistoryDatabase.JSON.readTree(raw);
                    if (!Fingerprints.hex(raw).equals(hash) || !input.at("/paper/baseId").asText().equals(paper.baseId())
                            || input.at("/paper/version").asInt()!=paper.version() || !Objects.equals(input.path("pdf").asText(null),pdf))
                        throw new IOException("既有论文分析输入快照冲突");
                    var value=HistoryDatabase.JSON.createObjectNode().put("inputHash",hash);
                    var entries=value.putArray("claims");
                    for (var claim:HistoryDatabase.JSON.readTree(r.getString(5))) {
                        if (entries.size()>=12) break;
                        var target=entries.addObject();
                        copy(claim,target,"section","kind","page","verification");
                        target.put("statement",excerpt(claim.path("statement").asText(),450))
                                .put("quote",excerpt(claim.path("quote").asText(),240));
                    }
                    String id=r.getString(1);
                    add(out,new Item(new Option("a"+id,"PAPER_ANALYSIS",excerpt(paper.title(),300)+" · 既有分析",version,
                            "模型判断继承原引文状态。片段匹配只说明文字出现，旧摘要可能与当前元数据不同。"),
                            owner,"claims/verification","paper_analysis:"+id,pdf,r.getString(6),value,null));
                }
            }
        }
    }

    /** 只可单选既有查询中的具体条目。查询文字不作为执行参数，也不发送其他命中项。 */
    private static void literature(Connection c,Map<String,Item> out,Set<String> keys) throws SQLException,IOException {
        try (var q=c.prepareStatement("""
                SELECT id,result::text FROM relation_event WHERE action='literature'
                ORDER BY (id=ANY(?)) DESC,finished_at DESC,id LIMIT ?
                """)) {
            var exact=ids(keys,'l',key->UUID.fromString(key.substring(0,36)));
            q.setArray(1,c.createArrayOf("uuid",exact)); q.setInt(2,10+exact.length);
            try (var r=q.executeQuery()) {
            while (r.next()) {
                String id=r.getString(1);
                var lookup=HistoryDatabase.JSON.readValue(r.getString(2),RelationLookup.Result.class);
                int index=0;
                for (var work:lookup.works()) {
                    var value=HistoryDatabase.JSON.createObjectNode().put("identifier",work.identifier())
                            .put("title",excerpt(work.title(),500)).put("kind",work.kind()).put("query",excerpt(lookup.query(),320));
                    String key=id+":"+index++;
                    add(out,new Item(new Option("l"+key,"LITERATURE",value.path("title").asText(),"查询记录 "+id,
                            "研究者选中的查询结果，只含书目；无法据此断定论文结论或学术新颖性。"),
                            work.identifier(),"query/works","relation_event:"+key,null,"仅单条结果",value,null));
                }
            }
            }
        }
    }

    private static void add(Map<String,Item> out,Item item) { out.put(item.option().key(),item); }
}
