/* 真正 PostgreSQL 上的关联与迁移回归。逐例随机 schema，固定元数据和独立事务。 */
package researchradar;

import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RelationStoreIT extends PostgresTestSchema {
    private static final Clock CLOCK=Clock.systemUTC();
    private static final RelationSources.Node PAPER=new RelationSources.Node("paper","2612.01234",1);
    private static final RelationSources.Node DATASET=new RelationSources.Node("candidate","0",null);

    /** 固定论文有两个版本；采用真实论文业务入口写入。 */
    void seedPaper(String summary) throws Exception {
        var sample=ArxivAtom.parse(ArxivScanTest.xml()).papers().getFirst();
        var first=new ArxivPaper(sample.baseId(),1,sample.title(),summary,sample.authors(), sample.primaryCategory(),
                sample.categories(),sample.published(),sample.updated(),null,sample.journal(),sample.abstractUrl(),sample.pdfUrl());
        var second=new ArxivPaper(sample.baseId(),2,sample.title(),summary,sample.authors(), sample.primaryCategory(),
                sample.categories(),sample.published(),sample.updated(),null,sample.journal(),sample.abstractUrl(),sample.pdfUrl());
        new PaperStore(env).save(List.of(first,second),new ArxivScan.Evidence(UUID.randomUUID(),DataCiteFixtures.WINDOW),CLOCK);
    }

    /** 正向、逆向共用物理页边，重复提取只追加运行事件。 */
    @Test void preservesPageAndReverseNavigation() throws Exception {
        database.importHistory(CandidateHistoryStore.decode(HistoryDatabase.JSON.readTree(file.toFile())));
        seedPaper("Compare https://github.com/org/repo. See also arXiv:hep-th/9901001.");
        try (var q=connection.createStatement()) {
            q.execute("INSERT INTO paper_fulltext VALUES ('2612.01234',1,repeat('a',64),'{}')");
            q.execute("INSERT INTO paper_text_page VALUES ('2612.01234',1,repeat('a',64),3,'See https://doi.org/10.2/ÄA')");
        }
        var store=new RelationStore(env,CLOCK);
        var first=UUID.randomUUID(); var repeat=UUID.randomUUID();
        store.extract(first,PAPER); store.extract(repeat,PAPER);
        assertEquals(3,store.event(first).result().added());
        assertEquals(0,store.event(repeat).result().added());
        var rows=store.list(PAPER,0,false,true).rows();
        var page=rows.stream().filter(r->r.edge().evidence().origin().page()!=null).findFirst().orElseThrow();
        assertEquals(3,page.edge().evidence().origin().page());
        assertEquals("a".repeat(64),page.edge().evidence().origin().pdfSha256());
        assertEquals("/candidates/0",page.target().href());
        var inverse=store.list(DATASET,0,false,true).rows().getFirst();
        assertTrue(inverse.incoming()); assertEquals(page.edge().id(),inverse.edge().id());
        assertEquals("/papers/2612.01234/1",inverse.sourceHref());
        assertEquals(RelationEvidence.Type.MENTION,inverse.edge().evidence().type());
        assertEquals(2,rows.stream().filter(r->r.state()==RelationLookup.State.UNVERIFIED).count());
        var check1=UUID.randomUUID(); var check2=UUID.randomUUID();
        store.verify(check1,page.edge().id(),null);
        store.verify(check2,page.edge().id(),null);
        assertEquals(RelationLookup.State.TARGET_FOUND,store.event(check1).result().state());
        assertEquals(RelationLookup.State.TARGET_FOUND,store.event(check2).result().state());
    }

    /** 基础身份与 v2 分别导航。数据集官方关系以原方向存储，逆向使用同一边。 */
    @Test void distinguishesArxivBaseAndVersionAcrossViews() throws Exception {
        database.importHistory(CandidateHistoryStore.decode(HistoryDatabase.JSON.readTree(file.toFile())));
        seedPaper("Version fixture");
        var store=new RelationStore(env,CLOCK);
        var server=DataCiteFixtures.serve(e->ZenodoClientTest.reply(e,200,"""
                {"data":{"attributes":{"doi":"10.2/Äa","relatedIdentifiers":[
                  {"relatedIdentifierType":"arXiv","relatedIdentifier":"2612.01234","relationType":"IsSupplementTo"},
                  {"relatedIdentifierType":"arXiv","relatedIdentifier":"2612.01234v2","relationType":"IsSupplementTo"}
                ]}}}
                """));
        try {
            var endpoint=java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var lookup=new RelationLookup(CLOCK,Map.of(RelationLookup.Platform.DATACITE,endpoint),directory.resolve("lock"),
                    java.time.Duration.ofSeconds(2),java.time.Duration.ofSeconds(3));
            var operation=UUID.randomUUID();
            store.enrich(operation,DATASET,store.source(DATASET),lookup);
            assertEquals(2,store.event(operation).result().added());
            var outgoing=store.list(DATASET,0,false,true).rows();
            assertEquals(List.of("/papers/2612.01234/2","/papers?base=2612.01234"),
                    outgoing.stream().map(r->r.target().href()).toList());
            assertTrue(outgoing.stream().allMatch(r->r.edge().evidence().statement().equals("IsSupplementTo")));
            assertEquals(1,store.list(PAPER,0,false,true).rows().size());
            assertEquals(2,store.list(new RelationSources.Node("paper","2612.01234",2),0,false,true).rows().size());
        } finally { server.stop(0); }
    }

    /** 同一路径去年属于一个 ID、后来分配给另一个 ID 时，绝不展示确切链接。 */
    @Test void reusedGithubPathConflictsWithAnOldSnapshot() throws Exception {
        seedPaper("Repository https://github.com/org/old");
        var source=ResourceSource.GITHUB_REPOSITORY;
        var resources=new ResourceStore(env);
        repo(resources,source,1,"org/old");
        repo(resources,source,1,"org/new");
        var store=new RelationStore(env,CLOCK);
        store.extract(UUID.randomUUID(),PAPER);
        var rename=store.list(PAPER,0,false,true).rows().getFirst();
        assertEquals(RelationLookup.State.UNVERIFIED,rename.state());
        assertNull(rename.target());
        repo(resources,source,2,"org/old");
        var conflict=store.list(PAPER,0,false,true).rows().getFirst();
        assertEquals(RelationLookup.State.CONFLICT,conflict.state());
        assertNull(conflict.target());
        var check=UUID.randomUUID();
        store.verify(check,conflict.edge().id(),null);
        assertEquals(RelationLookup.State.CONFLICT,store.event(check).result().state());
    }

    /** 用真实仓库序列写入两次观察，指定数字 ID 和路径模拟转移。 */
    private void repo(ResourceStore resources,ResourceSource source,int id,String path) throws Exception {
        var raw=ResourceScannerTest.record(source,id).put("full_name",path);
        var record=ResourceRecord.parse(source,raw);
        var run=new ResourceScanner.Run(UUID.randomUUID(),source,DataCiteFixtures.WINDOW);
        run.hits.put(record.stableId(),new ResourceScanner.Hit(record,Set.of("fixture")));
        resources.save(run,CLOCK);
    }

    /** 从真实模型 6 约束升级；DDL 冲突回滚，再按整行内容逐表比对。 */
    @Test void modelSixUpgradePreservesEveryOldTable() throws Exception {
        database.importHistory(CandidateHistoryStore.decode(HistoryDatabase.JSON.readTree(file.toFile())));
        seedPaper("migration fixture");
        var before=businessTables();
        try (var sql=connection.createStatement()) {
            dropKnowledge();
            sql.execute("DROP TABLE relation_event,relation_edge");
            sql.execute("DROP TABLE scan_console_task,research_evaluation,data_profile,data_file,data_inspection");
            sql.execute("ALTER TABLE migration_state DROP CONSTRAINT migration_state_format_version_check");
            sql.execute("UPDATE migration_state SET format_version=6");
            sql.execute("ALTER TABLE migration_state ADD CHECK(format_version=6)");
            var needsUpgrade=assertThrows(java.sql.SQLException.class,new RelationStore(env,CLOCK)::ready);
            assertEquals("P0046",needsUpgrade.getSQLState());
            sql.execute("CREATE TABLE relation_event(dummy integer)");
            assertThrows(java.sql.SQLException.class,database::upgrade);
            try (var r=sql.executeQuery("SELECT format_version,to_regclass('relation_edge') FROM migration_state")) {
                assertTrue(r.next()); assertEquals(6,r.getInt(1)); assertNull(r.getObject(2));
            }
            sql.execute("DROP TABLE relation_event");
            assertTrue(database.upgrade()); assertFalse(database.upgrade());
            assertEquals(before,businessTables());
        }
    }

    /** 排序后的完整行而非仅行数用于比对，迁移状态另行断言。 */
    private Map<String,String> businessTables() throws Exception {
        var values=new TreeMap<String,String>();
        try (var q=connection.createStatement(); var rows=q.executeQuery("""
                SELECT tablename FROM pg_tables WHERE schemaname=current_schema()
                AND tablename NOT IN ('migration_state','relation_edge','relation_event','data_profile','data_file','data_inspection') ORDER BY tablename
                """)) {
            try (var data=connection.createStatement()) {
                while (rows.next()) {
                    var name=rows.getString(1);
                    try (var r=data.executeQuery("SELECT jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)::text) FROM " + name + " t")) {
                        r.next(); values.put(name,r.getString(1));
                    }
                }
            }
        }
        return values;
    }
}
