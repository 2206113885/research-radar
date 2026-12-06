/* 关系模型 9 集成回归：用独立库模拟 8 升 9、真实证据组装及推理失败。 */
package researchradar;

import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

/** 用合成文件和可控服务模型，检查历史在完成、校验失败、超时和切换时的状态。 */
class ResearchOpportunityIT extends PostgresTestSchema {
    /** 先留下一份真实的模型 8 EDA 历史，再执行显式升级。 */
    @Test void migrationAndSingleSnapshotRetainLegacyRows() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load());
        UUID report=seed(env,directory);
        try (var sql=connection.createStatement()) {
            dropKnowledge();
            sql.execute("DROP TABLE scan_console_task,research_evaluation");
            sql.execute("ALTER TABLE migration_state DROP CONSTRAINT migration_state_format_version_check");
            sql.execute("UPDATE migration_state SET format_version=8");
            sql.execute("ALTER TABLE migration_state ADD CHECK(format_version=8)");
        }
        var data=new DataAnalysisStore(env);
        var before=data.report("candidate:0",report);
        var store=new ResearchOpportunityStore(env);
        var evidence=new ResearchEvidenceStore(store);
        var first=RelationSources.Node.requested("candidate","0",0);
        var other=RelationSources.Node.requested("candidate","1",0);
        assertEquals("P0048",assertThrows(java.sql.SQLException.class,()->evidence.catalog(first)).getSQLState());
        assertTrue(database.upgrade()); assertFalse(database.upgrade());
        assertEquals(before,data.report("candidate:0",report));
        assertEquals(new CandidateHistoryStore(file).load(),database.read());
        String version=evidence.catalog(first).versions().getFirst().key();
        String otherVersion=evidence.catalog(other).versions().getFirst().key();
        assertThrows(NoSuchElementException.class,()->evidence.prepare(other,otherVersion,List.of("d"+report)));
        var snapshot=evidence.prepare(first,version,List.of("d"+report));
        assertFalse(snapshot.input().contains("PRIVATE_CELL"));
        assertTrue(snapshot.input().contains("手工导入"));
        assertTrue(snapshot.input().contains("未绑定"));
        assertEquals(2,HistoryDatabase.JSON.readTree(snapshot.input()).at("/evidence/1/value/rows").asInt());
    }

    /** 模型 8 的平台响应容许缺少可选诊断，发送内容仍只保留清单和无明细的 Viewer 投影。 */
    @Test void projectsLegacyPlatformEvidenceWithoutRawValues() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load());
        var evidence=new ResearchEvidenceStore(new ResearchOpportunityStore(env));
        var node=RelationSources.Node.requested("candidate","0",0);
        String version=evidence.catalog(node).versions().getFirst().key();
        var meta=HistoryDatabase.JSON.readTree(evidence.prepare(node,version,List.of()).input()).at("/evidence/0/value");
        var data=new DataAnalysisStore(env);
        UUID manifest=UUID.randomUUID(),viewer=UUID.randomUUID();
        var stock=HistoryDatabase.JSON.readTree("""
                {"target":{"platform":"Zenodo","id":"placeholder"},"revision":"fixed-version","files":[],
                "limits":[],"evidence":[{"httpStatus":200,"body":"PRIVATE_MANIFEST"}]}
                """);
        var target=(com.fasterxml.jackson.databind.node.ObjectNode)stock.path("target");
        target.put("platform",meta.path("channel").asText().equals("ZENODO")?"Zenodo":"DataCite");
        target.put("id",meta.path("recordId").asText());
        var cached=HistoryDatabase.JSON.createObjectNode().put("repository","fixture/dataset").put("fetchedAt","fixture-date");
        cached.putArray("evidence").addObject().put("uri","https://fixture.example/statistics").put("httpStatus",200)
                .put("body","""
                        {"partial":true,"statistics":[{"column_name":"task_id","column_type":"string_label",
                          "column_statistics":{"n_unique":3,"nan_count":0,"frequencies":{"PRIVATE_LABEL":9}}}]}
                        """);
        data.inspection(node.key(),manifest,"manifest",Instant.now(),stock);
        data.inspection(node.key(),viewer,"viewer",Instant.now(),cached);
        var source=evidence.prepare(node,version,List.of("i"+manifest,"i"+viewer));
        assertTrue(source.input().contains("fixed-version"));
        assertFalse(source.input().contains("PRIVATE_MANIFEST"));
        assertFalse(source.input().contains("PRIVATE_LABEL"));
        var root=HistoryDatabase.JSON.readTree(source.input());
        assertEquals(3,root.at("/evidence/2/value/summaries/0/columnCounts/0/n_unique").asInt());
        assertEquals(0,root.at("/evidence/2/value/summaries/0/columnCounts/0/nan_count").asInt());
        assertTrue(root.at("/evidence/2/value/summaries/0/partial").asBoolean());
    }

    /** 固定报告、清单和观察都超出近期目录，再按真实历史键恢复。 */
    @Test void resolvesOldHubObservationAndEvidenceWithoutMixingVersions() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load());
        var source=ResourceSource.HF_DATASET;
        var resources=new ResourceStore(env);
        var clock=Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"),ZoneOffset.UTC);
        String oldRevision="a".repeat(40), newRevision="b".repeat(40), owner="resource:1";
        var data=new DataAnalysisStore(env);
        var inspection=UUID.randomUUID();
        for (int index=0;index<24;index++) {
            var raw=ResourceScannerTest.record(source,1).put("sha",index==0?oldRevision:newRevision);
            var record=ResourceRecord.parse(source,raw);
            var run=new ResourceScanner.Run(UUID.randomUUID(),source,ResourceScannerTest.WINDOW);
            run.hits.put(record.stableId(),new ResourceScanner.Hit(record,Set.of("bench")));
            resources.save(run,clock);
            var manifest=HistoryDatabase.JSON.createObjectNode().put("revision",index==0?oldRevision:newRevision);
            manifest.putObject("target").put("platform",DataPlatforms.HUB).put("id",raw.path("_id").asText());
            manifest.putArray("files");manifest.putArray("limits");
            data.inspection(owner,index==0?inspection:UUID.randomUUID(),"manifest",clock.instant().plusSeconds(index),manifest);
        }
        UUID eda=seed(env,directory,owner,inspection,oldRevision,DataPlatforms.HUB);
        var duplicate=(com.fasterxml.jackson.databind.node.ObjectNode)data.report(owner,eda).deepCopy();
        var fileId=UUID.fromString(duplicate.at("/file/id").asText());
        for (int index=1;index<=23;index++) {
            UUID id=UUID.randomUUID();
            duplicate.put("id",id.toString());
            Instant latest=Instant.now().plusSeconds(index);
            data.report(owner,id,fileId,latest,latest,duplicate);
        }
        var node=RelationSources.Node.stored(owner);
        var store=new ResearchEvidenceStore(new ResearchOpportunityStore(env));
        assertEquals(oldRevision,data.fixedTargets(node,1).getFirst().revision());
        assertEquals(newRevision,data.targets(node).getFirst().revision());
        assertThrows(NoSuchElementException.class,()->data.fixedTargets(RelationSources.Node.stored("resource:2"),1));
        assertEquals(DataAnalysisStore.AnalysisVersion.CURRENT,data.view(node,0,1L,null).analysisVersion());
        assertEquals(DataAnalysisStore.AnalysisVersion.OTHER,data.view(node,0).analysisVersion());
        assertFalse(data.view(node,0).reportVersions().containsKey(eda));
        assertEquals(DataAnalysisStore.AnalysisVersion.OTHER,data.view(node,0,24L,null,eda).reportVersions().get(eda));
        var recent=store.catalog(node);
        assertFalse(recent.versions().stream().anyMatch(o->o.key().equals("m1")));
        assertFalse(recent.options().stream().anyMatch(o->o.key().equals("d"+eda)));
        var fixed=store.catalog(node,"","d"+eda,List.of());
        assertEquals("m1",fixed.recommendedVersion());
        assertTrue(fixed.recommended().contains("i"+inspection));
        assertTrue(fixed.options().stream().anyMatch(o->o.key().equals("d"+eda)));
        assertTrue(store.prepare(node,"m1",List.of("d"+eda,"i"+inspection)).version().endsWith(oldRevision));
        assertThrows(WebCandidateQuery.InvalidParameter.class,()->store.prepare(node,"m24",List.of("d"+eda)));
        String missing="d"+UUID.randomUUID();
        assertThrows(NoSuchElementException.class,()->store.prepare(node,"m1",List.of("d"+eda,missing)));
    }

    /** 模型切换使旧确认失效。论文连接测试与已接纳评价共用同一个许可；失败不重试。 */
    @Test void jobsBindProviderAndShareAdmissionWithoutRetry() throws Exception {
        var store=new ResearchOpportunityStore(env);
        var snapshot=ResearchEvaluationTest.snapshot();
        var slot=new Semaphore(1);
        var fake=new Fixture();
        try (var research=new ResearchJobs(fake,store,slot,Clock.systemUTC());
             var paper=new AnalysisJobs(fake,null,null,slot)) {
            var old=research.preview(snapshot);
            fake.provider=ProviderId.DEEPSEEK;
            assertThrows(PlanHttp.Failure.class,()->research.start(old.id()));
            assertEquals(0,fake.calls);
            fake.provider=ProviderId.CHATGPT;
            var accepted=research.preview(snapshot);
            research.start(accepted.id());
            assertTrue(fake.entered.await(5,TimeUnit.SECONDS));
            assertThrows(PlanHttp.Failure.class,()->paper.start("",0,"test",0,0,true,fake.selected().fingerprint()));
            assertThrows(PlanHttp.Failure.class,()->research.start(accepted.id()));
            fake.release.countDown();
            await(research,accepted.id(),"validated");
            var ready=store.report(accepted.id());
            assertEquals(snapshot.input(),ready.evidence());
            assertEquals(snapshot.hash(),ready.sha256());
            assertEquals("actual-fixture",ready.entry().actualModel());
            assertEquals(23,ready.usage().path("input_tokens").asInt());
            assertEquals(1,store.list("resource:1","requirements","agent_trace","conditional",0).entries().size());
            assertEquals(0,store.list("resource:1","requirements","agent_trace","feasible",0).entries().size());
            assertTrue(ResearchMarkdown.render(ready).contains("澄清记录的任务级差异"));
            fake.mode="invalid";
            var invalid=research.preview(snapshot);
            research.start(invalid.id()); await(research,invalid.id(),"invalid");
            assertNull(store.report(invalid.id()).evaluation());
            assertEquals(2,fake.calls);
            fake.mode="timeout";
            var timeout=research.preview(snapshot);
            research.start(timeout.id()); await(research,timeout.id(),"failed");
            assertEquals("网络超时",store.report(timeout.id()).entry().diagnostic());
            assertEquals(1,store.report(timeout.id()).entry().requests());
            assertEquals(3,fake.calls);
        }
    }

    private static void await(ResearchJobs jobs,UUID id,String expected) throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while (jobs.task(id).active() && System.nanoTime()<until) Thread.sleep(25);
        assertEquals(expected,jobs.task(id).stage());
    }

    /** 真实 DuckDB 解析合成数据，再按模型 8 的文件登记契约持久化结果。 */
    static UUID seed(Map<String,String> env,Path directory) throws Exception {
        return seed(env,directory,"candidate:0",null,"","");
    }

    /** 同一合成文件可验证未绑定登记及固定清单登记。 */
    private static UUID seed(Map<String,String> env,Path directory,String owner,UUID inspection,String revision,String platform)
            throws Exception {
        var path=Files.writeString(directory.resolve("synthetic-research.jsonl"),"""
                {"task_id":"private-task","prompt":"PRIVATE_CELL","clarifications":["PRIVATE_CELL"]}
                {"task_id":"private-task","prompt":"PRIVATE_CELL","clarifications":[]}
                """);
        String sha=Fingerprints.hex(Files.readString(path));
        var data=new DataAnalysisStore(env);
        String verification=inspection==null?"fixture":"平台校验通过（sha256）";
        var stored=new DataFiles.Stored("synthetic-research.jsonl","jsonl",Files.size(path),sha,"manual",revision,"file",verification,"",platform,"");
        var now=Instant.now();
        UUID id=UUID.randomUUID(),file=UUID.randomUUID();
        data.file(owner,file,inspection,now,stored);
        var report=HistoryDatabase.JSON.createObjectNode().put("id",id.toString()).put("resource",owner);
        report.set("file",HistoryDatabase.JSON.valueToTree(data.file(owner,file)));
        report.set("analysis",DuckDataProfile.profile(path,"jsonl",10));
        data.report(owner,id,file,now,now,report);
        return id;
    }

    /** 模拟真实输出、格式错误和具有明确推理尝试标记的时限错误。 */
    private static final class Fixture implements LlmProvider {
        volatile ProviderId provider=ProviderId.CHATGPT;
        volatile int calls;
        volatile String mode="valid";
        final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        @Override public List<Model> models(String revision) { return List.of(); }
        @Override public Choice selected() { return new Choice(provider,"fixture","selected-model"); }
        @Override public Output infer(Choice choice,String instructions,String input) throws IOException {
            calls++; entered.countDown();
            try { if (!release.await(5,TimeUnit.SECONDS)) throw new IOException("fixture latch timeout"); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
            if (mode.equals("timeout")) {
                var failure=new PlanHttp.Failure("网络超时");
                failure.inferenceAttempted=true;
                throw failure;
            }
            return new Output("actual-fixture",mode.equals("invalid")?"malformed":ResearchEvaluationTest.answer(input).toString(),
                    Map.of("input_tokens",23L));
        }
    }
}
