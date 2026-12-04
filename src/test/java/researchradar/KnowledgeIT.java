/* 模型 11 回归：固定数据库资料、真实 JDBC 和最终 Web 制品。模型与平台网络在测试中断开。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 测试从随机 schema 的真实外键和工作台同源路径检查行为。 */
class KnowledgeIT extends WebJarTestServer {
    /** 标题相同的选题由位置区分，并使用已存在的合成论文、仓库和报告。 */
    @Test void stableTypedReferencesAndIdempotency() throws Exception {
        var data=seed(this);
        var store=new KnowledgeStore(env);
        favorite(store,"PAPER","2612.01234");
        var pinned=favorite(store,"PAPER_VERSION","2612.01234:1");
        assertEquals(pinned,favorite(store,"PAPER_VERSION","2612.01234:1"));
        favorite(store,"CANDIDATE","0");
        favorite(store,"SNAPSHOT","0:0:0");
        favorite(store,"RESOURCE",data.resource());
        favorite(store,"OBSERVATION",data.resource()+":"+data.observation());
        favorite(store,"PAPER_ANALYSIS",data.paperAnalysis());
        favorite(store,"DATA_FILE",data.file());
        favorite(store,"EDA",data.eda());
        favorite(store,"EVALUATION",data.evaluation());
        assertEquals(10, store.list("favorites","","","",null,false,0).path("items").size());
        assertThrows(WebCandidateQuery.InvalidParameter.class,()->favorite(store,"PAPER_VERSION","2612.01234:9"));
        assertThrows(WebCandidateQuery.InvalidParameter.class,()->favorite(store,"SNAPSHOT","0:900:1"));
        assertThrows(WebCandidateQuery.InvalidParameter.class,()->favorite(store,"EDA",UUID.randomUUID().toString()));
        assertThrows(WebCandidateQuery.InvalidParameter.class,()->favorite(store,"OBSERVATION","999:"+data.observation()));
        var newer=ArxivAtom.parse(ArxivScanTest.xml().replace("v1","v2")).papers();
        new PaperStore(env).save(newer,new ArxivScan.Evidence(UUID.randomUUID(),DataCiteFixtures.WINDOW),Clock.systemUTC());
        assertEquals(2,store.list("favorites","","PAPER","",null,false,0).at("/items/0/latest_version").intValue());
        assertEquals("/papers/2612.01234/1",store.detail("favorites",UUID.fromString(pinned),0,false).at("/item/href").asText());
        assertEquals(3,store.list("favorites","2612","","ARXIV",null,false,0).path("items").size(),
                "基础与版本收藏及论文分析满足编号搜索");
    }

    /** 标签、多个项目与笔记共享引用 UUID。删除归类记录后原资料和个人正文仍在。 */
    @Test void classificationAndCollectionsAreIndependent() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load());
        var store=new KnowledgeStore(env);
        String item=favorite(store,"CANDIDATE","0");
        String a=edit(store,Map.of("action","tag","id","","name","SATD"));
        String b=edit(store,Map.of("action","tag","id","","name","MSR"));
        for (String tag:List.of(a,b)) edit(store,Map.of("action","tag-link","id",item,"tag",tag,"value",true));
        edit(store,Map.of("action","tag","id",a,"name","复现"));
        var selected=store.list("favorites","","","",UUID.fromString(a),false,0).at("/items/0");
        assertEquals(2,selected.path("tags").size());
        assertTrue(selected.path("tags").toString().contains("复现"));
        edit(store,Map.of("action","delete-tag","id",a));
        assertEquals(1,store.list("favorites","","","",UUID.fromString(b),false,0).path("items").size());
        String first=project(store,"项目一"), second=project(store,"项目二");
        for (String project:List.of(first,second)) edit(store,Map.of("action","project-link",
                "id",project,"kind","CANDIDATE","key","0","value",true));
        String note=edit(store,Map.of("action","note","id","","parentType","project","parent",first,
                "kind","NOTE","title","个人观察","body","保留原文","completed",false));
        edit(store,Map.of("action","delete-project","id",first));
        assertEquals(item,store.detail("projects",UUID.fromString(second),0,true).at("/targets/items/0/id").asText());
        assertEquals(note,store.list("notes","","","",null,false,0).at("/items/0/id").asText());
        assertTrue(store.list("notes","","","",null,false,0).at("/items/0/project").isNull());
        assertEquals(2,database.read().candidates().size());
        // 在测试库使用 UTC 固定时刻，核对收藏筛选的起点和结束排除条件。
        try (var q=connection.prepareStatement("UPDATE kb_favorite SET created_at='2024-02-29T00:00:00Z' WHERE id=?")) {
            q.setObject(1,UUID.fromString(item)); q.executeUpdate();
        }
        var day=java.sql.Timestamp.from(Instant.parse("2024-02-29T00:00:00Z"));
        var next=java.sql.Timestamp.from(Instant.parse("2024-03-01T00:00:00Z"));
        assertEquals(1,store.list("favorites","","","",null,false,0,day,next).path("items").size());
        assertEquals(0,store.list("favorites","","","",null,false,0,null,day).path("items").size());
        assertEquals(1,store.list("favorites","","","",null,false,0).path("items").size());
    }

    /** 用户保存原选题位置，放弃仍保留原报告独立字节，笔记及事项可由第二实例读取。 */
    @Test void separateOpportunityAndNotes() throws Exception {
        var data=seed(this);
        var history=new ResearchOpportunityStore(env);
        var original=history.report(UUID.fromString(data.evaluation()));
        var store=new KnowledgeStore(env);
        var input=Map.of("action","save-opportunity","evaluation",data.evaluation(),"position",0);
        String opportunity=edit(store,input);
        assertEquals(opportunity,edit(store,input));
        assertThrows(WebCandidateQuery.InvalidParameter.class,()->edit(store,Map.of("action","save-opportunity",
                "evaluation",data.evaluation(),"position",2)));
        edit(store,Map.of("action","opportunity","id",opportunity,"title","个人标题","judgment","个人判断",
                "plan","个人实验计划","status","放弃","reason","需要额外字段"));
        String body="<script>bad</script>\n[unsafe](javascript:alert(1))";
        String note=edit(store,Map.of("action","note","id","","parentType","opportunity","parent",opportunity,
                "kind","TASK","title","核对连接键","body",body,"completed",false));
        assertEquals(1,store.list("opportunities","","","",null,false,0).at("/items/0/pending").asInt());
        edit(store,Map.of("action","note-status","id",note,"completed",true));
        assertEquals(0,store.list("opportunities","","","",null,false,0).at("/items/0/pending").asInt());
        var actual=new KnowledgeStore(env).detail("opportunities",UUID.fromString(opportunity),0,true);
        assertEquals("放弃",actual.at("/item/status").asText());
        assertEquals("需要额外字段",actual.at("/changes/items/0/reason").asText());
        assertTrue(actual.at("/notes/items/0/completed").asBoolean());
        assertEquals(body,actual.at("/notes/items/0/body").asText());
        assertEquals(original.sha256(),actual.at("/item/evidence_hash").asText());
        assertEquals(original,history.report(UUID.fromString(data.evaluation())));
        assertFalse(actual.has("evidence_text"));
        assertTrue(KnowledgeMarkdown.render(actual).contains("\n    <script>bad</script>"));
    }

    /** 两页 SQL 排序不跳项，真实模型 10 升级保留全部旧表字节投影。 */
    @Test void modelTenUpgradeAndDatabasePagination() throws Exception {
        seed(this);
        dropKnowledge();
        try (var sql=connection.createStatement()) {
            sql.execute("ALTER TABLE migration_state DROP CONSTRAINT migration_state_format_version_check");
            sql.execute("UPDATE migration_state SET format_version=10");
            sql.execute("ALTER TABLE migration_state ADD CHECK(format_version=10)");
        }
        var before=oldRows();
        var store=new KnowledgeStore(env);
        assertEquals("P0050",assertThrows(java.sql.SQLException.class,
                ()->store.list("projects","","","",null,false,0)).getSQLState());
        assertTrue(database.upgrade());
        assertFalse(database.upgrade());
        assertEquals(before,oldRows());
        try (var sql=connection.createStatement(); var rows=sql.executeQuery("SELECT imported FROM migration_state")) {
            assertTrue(rows.next()); assertTrue(rows.getBoolean(1));
        }
        for (int i=0;i<22;i++) project(store,"项目 "+i);
        var first=store.list("projects","项目","","",null,true,0);
        var second=store.list("projects","项目","","",null,true,1);
        assertTrue(first.path("hasNext").asBoolean()); assertEquals(20,first.path("items").size());
        assertFalse(second.path("hasNext").asBoolean()); assertEquals(2,second.path("items").size());
        assertEquals("项目 20",second.at("/items/0/title").asText());
    }

    /** 用最终 JAR 验证独立正文边界、权限与无联网副作用。父类断言代理没有收到连接。 */
    @Test void jsonBoundaryOnlyAppliesToKnowledgeEdit() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load());
        start();
        assertEquals(403,post("knowledge/edit","{}","application/json","").statusCode());
        stopProcess();
        start(0,true);
        String body=HistoryDatabase.JSON.writeValueAsString(Map.of("action","note","id","","parentType","","parent","",
                "kind","NOTE","title","安全输入","body","<img src=x>","completed",false));
        assertEquals(200,post("knowledge/edit",body,"application/json","").statusCode());
        assertEquals(403,post("knowledge/edit",body,"application/json","https://example.org").statusCode());
        assertEquals(415,post("knowledge/edit",body,"text/plain","").statusCode());
        assertEquals(400,post("knowledge/edit?note=bad",body,"application/json","").statusCode());
        assertEquals(413,post("knowledge/edit","x".repeat(32_769),"application/json","").statusCode());
        assertEquals(400,post("knowledge/edit","{\"action\":\"tag\",\"action\":\"note\"}","application/json","").statusCode());
        assertEquals(400,post("knowledge/edit","{\"action\":\"tag\",\"id\":\"\",\"name\":\"foo\",\"path\":\"/etc/passwd\"}","application/json","").statusCode());
        assertEquals(400,post("scans",body,"application/json","").statusCode());
        assertEquals("INVALID_PARAMETER",get("knowledge/notes?q=note",400).path("code").asText());
        assertEquals(1,get("knowledge/notes",200).path("items").size());
    }

    /** HTTP 使用固定控制头，分别选定不合法的媒体和 Origin。 */
    private HttpResponse<String> post(String path,String body,String type,String origin) throws Exception {
        var request=HttpRequest.newBuilder(URI.create(base+path)).header("X-Radar-Scan","1").header("Content-Type",type);
        if (!origin.isEmpty()) request.header("Origin",origin);
        return client.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }

    /** 只读取旧表投影，不读凭据或缓存。 */
    private Map<String,String> oldRows() throws Exception {
        var result=new java.util.TreeMap<String,String>();
        try (var sql=connection.createStatement(); var names=sql.executeQuery("""
                SELECT tablename FROM pg_tables WHERE schemaname=current_schema()
                AND tablename<>'migration_state' AND left(tablename,3)<>'kb_'
                """)) {
            while (names.next()) {
                String name=names.getString(1);
                try (var data=connection.createStatement();
                     var rows=data.executeQuery("SELECT md5(coalesce(string_agg(to_jsonb(t)::text,'' ORDER BY to_jsonb(t)::text),'')) FROM "+name+" t")) {
                    assertTrue(rows.next());
                    result.put(name,rows.getString(1));
                }
            }
        }
        return result;
    }

    /** 各种现有业务键经正常业务保存或真实约束下的固定记录建立。 */
    static Fixture seed(PostgresTestSchema test) throws Exception {
        test.database.importHistory(new CandidateHistoryStore(test.file).load());
        Instant now=Instant.parse("2026-12-04T10:00:00Z");
        new PaperStore(test.env).save(ArxivAtom.parse(ArxivScanTest.xml()).papers(),
                new ArxivScan.Evidence(UUID.randomUUID(),DataCiteFixtures.WINDOW),Clock.systemUTC());
        UUID paper=UUID.randomUUID();
        try (var q=test.connection.prepareStatement("""
                INSERT INTO paper_analysis(id,base_id,version,mode,requested_model,template,started,state)
                VALUES (?,'2612.01234',1,'abstract','fixture','fixture',now(),'failed')
                """)) { q.setObject(1,paper); q.executeUpdate(); }
        var run=new ResourceScanner.Run(UUID.randomUUID(),ResourceSource.GITHUB_REPOSITORY,DataCiteFixtures.WINDOW,now);
        var record=ResourceRecord.parse(ResourceSource.GITHUB_REPOSITORY,ResourceScannerTest.record(ResourceSource.GITHUB_REPOSITORY,77));
        run.hits.put(record.stableId(),new ResourceScanner.Hit(record,java.util.Set.of("合成证据")));
        new ResourceStore(test.env).save(run,Clock.systemUTC());
        String resource, observation;
        try (var sql=test.connection.createStatement(); var r=sql.executeQuery("SELECT resource_id,seq FROM resource_observation")) {
            assertTrue(r.next()); resource=r.getString(1); observation=r.getString(2);
        }
        UUID eda=ResearchOpportunityIT.seed(test.env,test.directory), evaluation=UUID.randomUUID();
        var report=new DataAnalysisStore(test.env).report("candidate:0",eda);
        var file=report.at("/file/id").asText();
        var organizer=new ResearchOpportunityStore(test.env);
        var evidence=new ResearchEvidenceStore(organizer);
        var owner=RelationSources.Node.requested("candidate","0",0);
        var input=evidence.prepare(owner,evidence.catalog(owner).versions().getFirst().key(),List.of("d"+eda));
        organizer.begin(evaluation,input,new LlmProvider.Choice(ProviderId.CHATGPT,"fixture","fixture-model"));
        JsonNode result=ResearchEvaluationTest.answer(input.input());
        organizer.finish(evaluation,"validated",1,1,null,"response.completed",null,result.toString());
        return new Fixture(resource,observation,paper.toString(),eda.toString(),file,evaluation.toString());
    }

    /** Web 与仓库场景共享固定证据主键。 */
    record Fixture(String resource,String observation,String paperAnalysis,String eda,String file,String evaluation) {}

    /** 直接走生产编辑验证器。 */
    private static String edit(KnowledgeStore store,Map<String,?> fields) throws Exception {
        var bytes=HistoryDatabase.JSON.writeValueAsString(fields).getBytes(StandardCharsets.UTF_8);
        return store.edit(KnowledgeInput.parse(bytes)).path("id").asText();
    }

    /** @return 收藏的本机引用 UUID */
    private static String favorite(KnowledgeStore s,String kind,String key) throws Exception {
        return edit(s,Map.of("action","favorite","kind",kind,"key",key,"value",true));
    }

    /** @return 项目 UUID */
    private static String project(KnowledgeStore s,String title) throws Exception {
        return edit(s,Map.of("action","project","id","","title",title,"goal","合成计划","status","调研中"));
    }
}
