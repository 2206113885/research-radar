/* 前后端联合验收：JUnit 管理数据库、服务、测试目录，Playwright 从浏览器操作最终制品。 */
package researchradar;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

/** 通过 -Dradar.browser=true 显式选择需要本机浏览器的验收；复用既有测试隔离规则。 */
@EnabledIfSystemProperty(named = "radar.browser", matches = "true")
class WorkbenchBrowserIT extends WebJarTestServer {
    /** @param scenario 按标题选取场景。只将 URL 和本例目录交给浏览器，不把凭据传给 Node。 */
    private void browser(String scenario) throws Exception {
        var builder = new ProcessBuilder("npm", "run", "e2e", "--", "--grep", scenario);
        var log = directory.resolve("browser-" + scenario + ".log");
        builder.directory(Path.of("frontend").toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        var environment = builder.environment();
        environment.keySet().removeIf(key -> key.startsWith("RADAR_DB_") || key.startsWith("RADAR_TEST_DB_")
                || key.equals(ProviderId.VLLM.variable) || key.equals(ProviderId.OPENAI.variable) || key.equals(ProviderId.DEEPSEEK.variable));
        for (var source : ResourceSource.values()) environment.remove(source.tokenVariable);
        environment.put("RADAR_BROWSER_URL", base.replace("/api/v1/", ""));
        environment.put("RADAR_BROWSER_DIRECTORY", directory.toString());
        var process = builder.start();
        try {
            assertTrue(process.waitFor(120, TimeUnit.SECONDS), "浏览器场景超时");
            String output = Files.readString(log);
            System.out.println(output);
            assertEquals(0, process.exitValue(), output);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    /** 最终 Web JAR 把确定性 EDA、双步确认、回环推理、历史筛选和两种导出串起来。 */
    @Test void researchOpportunityWorkbench() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load());
        ResearchOpportunityIT.seed(env,directory);
        try (var local=new LocalFixture(ProviderId.OLLAMA,"")) {
            local.mode="research";
            env.put("FIXTURE_RADAR_OLLAMA_BASE_URL",local.address);
            start(local.server.getAddress().getPort());
            browser("科研机会评价与导出");
            assertEquals(1,local.calls.get());
            assertEquals(0,local.badRequests.get());
            assertFalse(local.received.contains("PRIVATE_CELL"));
        }
    }

    /** 在最终 Web 制品上预览日期、确认单源扫描、回填同一范围并检查重叠去重。 */
    @Test void manualScanConsole() throws Exception {
        database.importHistory(CandidateHistory.empty());
        var requests = new java.util.concurrent.atomic.AtomicInteger();
        var response = ZenodoFixtures.numberedPage(7001, 1, 1, null);
        ((ObjectNode) response.at("/hits/hits/0")).put("created", "2026-12-01T08:00:00Z");
        var server = DataCiteFixtures.serve(exchange -> {
            requests.addAndGet(100);
            ZenodoClientTest.reply(exchange, 500, "{}");
        });
        server.createContext("/records", exchange -> {
            requests.incrementAndGet();
            ZenodoClientTest.reply(exchange, 200, response.toString());
        });
        try {
            start(server.getAddress().getPort());
            assertEquals(0, requests.get(), "启动服务不触发来源请求");
            browser("自主扫描控制台历史补采");
            assertEquals(2, requests.get(), "两次明确确认各发出一个来源请求");
            assertEquals(1, database.read().candidates().size());
        } finally { server.stop(0); }
    }

    /** 最终制品通过页面收藏、建立集合、保存原选题和编辑私有笔记。 */
    @Test void personalResearchWorkbench() throws Exception {
        var fixture=KnowledgeIT.seed(this);
        Files.writeString(directory.resolve("knowledge-fixture.json"),
                HistoryDatabase.JSON.writeValueAsString(fixture));
        start(0,true);
        browser("个人科研收藏与选题");
        var store=new KnowledgeStore(env);
        assertEquals(4,store.list("favorites","","","",null,false,0).path("items").size());
        assertEquals(1,store.list("projects","","","",null,false,0).path("items").size());
        assertEquals("准备实验",store.list("opportunities","","","",null,false,0).at("/items/0/status").asText());
        assertEquals(1,new ResearchOpportunityStore(env).list("","","","",0).entries().size());
    }

    /** 未导入的独立 schema 触发真实 503，并同时验证默认关闭的写开关。 */
    @Test void unavailableReadOnly() throws Exception {
        start();
        browser("只读");
    }

    /** 指向未监听的回环端口，检查连接失败及接纳后的真实前置检查终态。 */
    @Test void unavailableDatabase() throws Exception {
        try (var port = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            env.put("RADAR_DB_PORT", Integer.toString(port.getLocalPort()));
        }
        start(0, true);
        browser("数据库断开");
        browser("未配置密钥仍可选择会员");
    }

    /** 在最终 JAR 中以固定摘要生成数据集边，浏览器从论文正向进入数据集，再沿入向返回。 */
    @Test void relationNavigation() throws Exception {
        database.importHistory(CandidateHistoryStore.decode(HistoryDatabase.JSON.readTree(file.toFile())));
        var xml=ArxivScanTest.xml().replace("code review.","code review. https://doi.org/10.2/ÄA");
        var papers=ArxivAtom.parse(xml).papers();
        assertTrue(papers.getFirst().summary().contains("https://doi.org/10.2/ÄA"));
        new PaperStore(env).save(papers,new ArxivScan.Evidence(java.util.UUID.randomUUID(),DataCiteFixtures.WINDOW),
                java.time.Clock.systemUTC());
        start(0,true);
        browser("关联科研资源");
    }

    /** 浏览器从固定导入目录登记数据，启动实际 DuckDB 子进程，并下载两种报告。 */
    @Test void dataAnalysisWorkbench() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load());
        DataAnalysisIT.importFixture(directory);
        start(0,true);
        browser("数据分析与双格式导出");
    }

    /** 数据库先导入含时期回退的合成历史，再由真实异步扫描追加新身份。 */
    @Test void interactiveWorkbench() throws Exception {
        var seed = (ObjectNode) HistoryDatabase.JSON.readTree(file.toFile());
        var metadata = (ObjectNode) seed.at("/candidates/1/sources/0/snapshots/0");
        metadata.put("landingPage", "javascript:void(0)");
        metadata.putArray("titles").add("<script>/* synthetic */</script>");
        database.importHistory(CandidateHistoryStore.decode(seed));
        var titles = List.of("持续集成中的构建失败与修复", "代码审查意见与修改轨迹", "开源仓库测试覆盖观测",
                "缺陷报告的复现记录", "依赖更新与构建稳定性", "测试生成工具比较", "需求变更追踪记录",
                "开发者协作与合并请求", "编译器诊断样本", "软件演化中的接口迁移", "回归测试选择", "代码生成评测样本 <script>/* synthetic */</script>");
        var records = ZenodoFixtures.numberedPage(100, titles.size(), titles.size(), null);
        for (int index = 0; index < titles.size(); index++) {
            var recordMetadata = (ObjectNode) records.at("/hits/hits/" + index + "/metadata");
            recordMetadata.put("title", titles.get(index));
            recordMetadata.put("description", "公开合成样本 · software engineering · <strong>观察原文</strong>");
        }
        // 第二个来源等待浏览器确认“采集中”，文件信号仅在本例临时目录内可见。
        var server = DataCiteFixtures.serve(exchange -> {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(24);
            while (!Files.exists(directory.resolve("release-source")) && System.nanoTime() < end) {
                try { Thread.sleep(30); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); return; }
            }
            ZenodoClientTest.reply(exchange, 200, DataCiteFixtures.single(DataCiteFixtures.first()));
        });
        server.createContext("/api/datasets", exchange -> {
            // 浏览器先观察 active 并验证第二个任务被拒绝，再释放合成来源。
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
            while (!Files.exists(directory.resolve("release-resource")) && System.nanoTime() < end) {
                try { Thread.sleep(20); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
            }
            ResourceScannerTest.browserHub(exchange);
        });
        Files.writeString(directory.resolve("resource-words"),"bench");
        var plan = new PlanFixture(server);
        var openai=new KeyApiFixture(server,ProviderId.OPENAI);
        var deepseek=new KeyApiFixture(server,ProviderId.DEEPSEEK);
        server.createContext("/records", exchange -> ZenodoClientTest.reply(exchange, 200, records.toString()));
        server.createContext("/pdf/2612.01234v1",PdfPipelineTest::pdf);
        server.createContext("/atom", exchange -> ZenodoClientTest.reply(exchange, 200, ArxivScanTest.xml()));
        try(var ollama=new LocalFixture(ProviderId.OLLAMA,"");var vllm=new LocalFixture(ProviderId.VLLM,"fixture-local")) {
            env.put("FIXTURE_RADAR_OLLAMA_BASE_URL",ollama.address);
            env.put("FIXTURE_RADAR_VLLM_BASE_URL",vllm.address);
            start(server.getAddress().getPort());
            // 故意使数据集词表无效，验证论文页面的写开关、配置与查询均可独立使用。
            var datasetWords = Files.createDirectories(directory.resolve("config")).resolve("keywords.txt");
            Files.writeString(datasetWords, "# 无有效数据集词\n");
            try { browser("论文雷达"); } finally { Files.delete(datasetWords); }
            // 新版标题可区分两版；浏览器必须能从最新记录返回已缓存的旧版。
            var newer = ArxivAtom.parse(ArxivScanTest.xml().replace("v1","v2")
                    .replace("Test generation &amp; code review","Version two metadata")).papers();
            new PaperStore(env).save(newer,new ArxivScan.Evidence(java.util.UUID.randomUUID(),DataCiteFixtures.WINDOW),
                    java.time.Clock.systemUTC());
            browser("科研资源扫描");
            browser("切换指定论文版本");
            browser("会员模型与科研分析");
            assertEquals(3,plan.responses.get(),"测试、摘要、部分正文各发一次");
            assertEquals(2,new AnalysisHistory(env).list("2612.01234",1,0).size());
            assertTrue(new AnalysisHistory(env).list("2612.01234",2,0).isEmpty());
            var history=new AnalysisHistory(env);
            var oldReports=new java.util.ArrayList<AnalysisHistory.Report>();
            for(var entry:history.list("2612.01234",1,0)) oldReports.add(history.report(entry.id()));
            browser("切换云端服务商与分析历史");
            assertEquals(3,plan.responses.get()); assertEquals(1,openai.responses.get()); assertEquals(1,deepseek.responses.get());
            assertEquals(0,openai.wrongKeys.get()+deepseek.wrongKeys.get());
            for(var before:oldReports) assertEquals(before,history.report(before.entry().id()));
            assertEquals(List.of("DeepSeek API","OpenAI API","ChatGPT","ChatGPT"),
                    history.list("2612.01234",1,0).stream().map(AnalysisHistory.Entry::provider).toList());
            browser("本地推理");
            assertEquals(2,ollama.calls.get()); assertEquals(2,vllm.calls.get());
            assertEquals(0,ollama.badRequests.get()+vllm.badRequests.get());
            assertEquals(List.of("vLLM","Ollama","DeepSeek API","OpenAI API","ChatGPT","ChatGPT"),
                    history.list("2612.01234",1,0).stream().map(AnalysisHistory.Entry::provider).toList());
            for(var before:oldReports) assertEquals(before,history.report(before.entry().id()));
            assertEquals(3,plan.responses.get()); assertEquals(1,openai.responses.get()); assertEquals(1,deepseek.responses.get());
            browser("工作台");
            try (var ddl = connection.createStatement()) {
                ddl.execute("INSERT INTO scan_run(run_id,event,markdown) VALUES "
                        + "('fixture-raw','{}','<script>/* synthetic */</script>')");
                // 约束延迟到 COMMIT，复用 JDBC 对完成状态未知的既有处理。
                ddl.execute("CREATE FUNCTION unknown_commit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                        + "RAISE EXCEPTION USING ERRCODE='40003', MESSAGE='fixture'; END $$");
                ddl.execute("CREATE CONSTRAINT TRIGGER unknown_commit AFTER INSERT ON scan_run "
                        + "DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION unknown_commit()");
                browser("提交核对");
            }
        } finally {
            server.stop(0);
        }
    }
}
