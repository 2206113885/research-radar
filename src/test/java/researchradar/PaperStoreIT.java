/* PostgreSQL 集成测试。每次使用临时 schema，对版本、事务和升级都从新连接读回。 */
package researchradar;

import java.sql.SQLException;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 固定来源时间和发现时间，跨轮只改变输入版本或故障位置。 */
class PaperStoreIT extends PostgresTestSchema {
    private final Clock clock = Clock.fixed(DataCiteFixtures.WINDOW.end(), ZoneOffset.UTC);

    /** 生成与同一窗口绑定的新运行主键。 */
    private ArxivScan.Evidence event() {
        return new ArxivScan.Evidence(UUID.randomUUID(), DataCiteFixtures.WINDOW);
    }

    /** 首见、重见与升版分别计数；重复运行标识导致最后一条 SQL 失败，前面的论文写入也须回滚。 */
    @Test void classifiesVersionsAndRollsBack() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load());
        var previous = database.read();
        var store = new PaperStore(env);
        var xml = ArxivScanTest.xml();
        var first = ArxivAtom.parse(xml).papers();
        var discovered = event();
        store.save(first,discovered,clock);
        assertEquals(1,discovered.fresh);
        var known = event();
        store.save(first,known,clock);
        assertEquals(1,known.known);
        var updated = event();
        store.save(ArxivAtom.parse(xml.replace("v1","v2")).papers(),updated,clock);
        assertEquals(1,updated.changed);
        assertThrows(SQLException.class, () -> store.save(ArxivAtom.parse(xml.replace("01234","99999")).papers(),updated,clock));
        var rows = store.list("review","cs.HC",true,0,10);
        assertEquals(1,rows.total());
        var row = rows.items().getFirst();
        assertEquals(List.of(1,2),row.versions());
        assertEquals(2,row.paper().version());
        assertEquals(clock.instant().toString(),row.firstSeen());
        assertEquals(0,store.list("%","",false,0,10).total());
        assertEquals(3,store.recent().size());
        assertEquals(previous,database.read());
    }

    /** 先发现 v3，再补 v1，随后确认 v1 并补入 DOI。入库、列表和存档保留各自比较语义。 */
    @Test void backfillsOlderVersionAndDistinguishesMetadataCorrection() throws Exception {
        var store = new PaperStore(env);
        String xml = ArxivScanTest.xml();
        var v3 = ArxivAtom.parse(xml.replace("v1","v3")).papers();
        var v1 = ArxivAtom.parse(xml).papers();
        store.save(v3,event(),clock);
        var lower = event();
        store.save(v1,lower,clock);
        assertEquals(1,lower.changed);
        assertEquals("补录较低历史版本",lower.versionObservations.getFirst().kind());
        var same = event();
        store.save(v1,same,clock);
        assertEquals("同版本重复确认",same.versionObservations.getFirst().kind());
        var corrected = event();
        store.save(ArxivAtom.parse(xml.replace("</entry>","<ax:doi>10.1000/fixed</ax:doi></entry>")).papers(), corrected,clock);
        assertEquals(1,corrected.known);
        assertEquals("同版本元数据更新",corrected.versionObservations.getFirst().kind());
        var rows = store.list("","",false,0,10);
        assertEquals(1,rows.total());
        assertEquals(List.of(1,3),rows.items().getFirst().versions());
        assertEquals(3,rows.items().getFirst().paper().version());
        var higher = event();
        store.save(ArxivAtom.parse(xml.replace("v1","v4")).papers(),higher,clock);
        assertEquals("新发现更高版本",higher.versionObservations.getFirst().kind());
        assertEquals(5,store.recent().size());
    }

    /** 让首次提交顺序与修订顺序相反，第二页必须仍按所选时间排序，越界页保留总数。 */
    @Test void sortsAndPagesLatestVersions() throws Exception {
        var store = new PaperStore(env);
        String xml = ArxivScanTest.xml();
        var old = ArxivAtom.parse(xml).papers().getFirst();
        var newer = ArxivAtom.parse(xml.replace("01234","01235")
                .replace("01T01:00","01T00:30").replace("01T02:00","02T00:00")).papers().getFirst();
        store.save(List.of(old,newer),event(),clock);
        assertEquals(old.baseId(),store.list("","",false,0,1).items().getFirst().paper().baseId());
        assertEquals(old.baseId(),store.list("","",true,1,1).items().getFirst().paper().baseId());
        var beyond = store.list("","",false,2,1);
        assertEquals(2,beyond.total());
        assertTrue(beyond.items().isEmpty());
    }

    /** 一页成功后第二页格式错误；应持久保存失败证据，并使已读第一页也无法进入论文历史。 */
    @Test void failedCollectionIsAtomic() throws Exception {
        var server = DataCiteFixtures.serve(e -> ZenodoClientTest.reply(e,200,
                e.getRequestURI().toString().endsWith("start=0")
                        ? ArxivScanTest.xml().replace(">1</o:totalResults>",">2</o:totalResults>") : "<feed>"));
        try {
            var store = new PaperStore(env);
            var scan = new ArxivScan(DataCiteFixtures.endpoint(server),directory.resolve("lock"),directory.resolve("words"));
            var result = store.scan(scan,clock,UUID.randomUUID());
            assertEquals("采集失败",result.outcome);
            assertEquals(2,result.requests.size());
            assertEquals(1,result.pages.size());
            assertEquals(0,store.list("","",false,0,10).total());
            assertEquals(result.outcome,store.recent().getFirst().get("outcome"));
        } finally { server.stop(0); }
    }

    /** 构造真实模型 2，验证旧运行简报和候选历史跨升级逐值相同，并核验重复升级。 */
    @Test void upgradesModelTwoWithEvents() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load());
        var previous = database.read();
        try (var ddl = connection.createStatement()) {
            dropKnowledge();
            ddl.execute("DROP TABLE relation_event,relation_edge,resource_observation,resource_identity,resource_run,paper_analysis,paper_text_page,paper_fulltext,paper_run,paper_version,paper");
            ddl.execute("DROP TABLE scan_console_task,research_evaluation,data_profile,data_file,data_inspection");
            ddl.execute("ALTER TABLE migration_state DROP CONSTRAINT migration_state_format_version_check");
            ddl.execute("UPDATE migration_state SET format_version=2");
            ddl.execute("ALTER TABLE migration_state ADD CHECK (format_version=2)");
            ddl.execute("INSERT INTO scan_run(run_id,event,markdown) VALUES ('original','{}','原文')");
            assertThrows(SQLException.class,new PaperStore(env)::ready);
            assertEquals(previous,database.read());
            assertTrue(database.upgrade());
            assertFalse(database.upgrade());
            assertEquals(previous,database.read());
            assertEquals("原文",database.runs().get("original").markdown());
        }
    }
}
