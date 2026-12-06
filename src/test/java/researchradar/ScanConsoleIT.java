/* 统一扫描集成回归：真实 PostgreSQL，固定时间和回环响应，不访问真实平台或模型。 */
package researchradar;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 每个用例获得一个独立 schema，核对进度账本、旧事件、简报与资源去重。 */
class ScanConsoleIT extends PostgresTestSchema {
    /** 实际工作时间固定在历史窗口之后。 */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-04T12:34:56.789Z"), ZoneOffset.UTC);
    private static final String START = "2026-11-30T00:00:00Z";
    private static final String END = "2026-12-02T13:00:00Z";

    /** 一源成功后一源 HTTP 失败，已提交历史和简报仍可查；重叠补采复用历史身份。 */
    @Test void partialAndReplayKeepCommittedSource() throws Exception {
        database.importHistory(CandidateHistory.empty());
        var body = ZenodoFixtures.numberedPage(902, 1, 1, null).toString();
        var pickedQueries = new ArrayList<String>();
        var denied = new AtomicInteger();
        var server = DataCiteFixtures.serve(exchange -> {
            denied.incrementAndGet();
            ZenodoClientTest.reply(exchange, 400, "{}");
        });
        server.createContext("/api/records", exchange -> {
            synchronized (pickedQueries) { pickedQueries.add(exchange.getRequestURI().getRawQuery()); }
            ZenodoClientTest.reply(exchange, 200, body);
        });
        try {
            var words = writeWords();
            var console = console(server, words);
            var plan = console.plan("DATACITE,ZENODO", "", START, END, "");
            Files.writeString(words, "must not be reloaded");
            var first = execute(console, plan);
            assertEquals(ScanConsole.State.PARTIAL, first.state());
            var zenodo = first.steps().getFirst();
            assertEquals(ScanConsole.State.COMPLETE, zenodo.state());
            assertEquals(1, zenodo.result().added());
            assertEquals(1, zenodo.result().items().size());
            assertEquals("/candidates/0", zenodo.result().items().getFirst().link(), "已提交来源应定位库内稳定候选号");
            assertEquals(plan.sources().getFirst().queries(), zenodo.result().requests());
            assertEquals(List.of("平台返回 HTTP 400"), first.steps().getLast().result().limits().stream()
                    .filter(s -> s.contains("HTTP")).toList());
            assertEquals(1, denied.get());
            assertEquals(1, database.read().candidates().size());
            var event = database.runs().get(zenodo.runId());
            assertEquals(List.of("Zenodo"), java.util.stream.StreamSupport.stream(
                    java.util.Spliterators.spliteratorUnknownSize(event.event().path("sources").fieldNames(), 0), false).toList());
            assertEquals(CLOCK.instant().toString(), event.event().path("startedAt").asText());
            assertEquals(CLOCK.instant().toString(), event.event().path("observedAt").asText());
            assertEquals(END, event.event().path("windowEnd").asText());
            assertTrue(event.published());
            assertTrue(event.markdown().contains("单来源采集成功"));
            assertEquals(event.markdown(), Files.readString(directory.resolve("reports").resolve(zenodo.runId() + ".md")));
            assertEquals(first, console.get(first.id()));

            Files.writeString(words, "software engineering");
            var replay = execute(console, console.plan("ZENODO", "", "2026-12-01T00:00:00Z", END, ""));
            assertEquals(ScanConsole.State.COMPLETE, replay.state());
            assertEquals(1, replay.steps().getFirst().result().repeated());
            assertEquals(0, replay.steps().getFirst().result().added());
            assertEquals(1, database.read().candidates().size());
            assertEquals(2, console.list(0).items().size());
            assertEquals(2, pickedQueries.size());
            assertTrue(pickedQueries.getFirst().contains("software%20engineering"));
            assertFalse(pickedQueries.getFirst().contains("must%20not"));
        } finally { server.stop(0); }
    }

    /** 数据库发出结果未知状态时，来源原运行号保留，未报告新增数也没有重发。 */
    @Test void uncertainCommitRetainsOriginalId() throws Exception {
        database.importHistory(CandidateHistory.empty());
        try (var ddl = connection.createStatement()) {
            ddl.execute("CREATE FUNCTION fixture_unknown() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                    + "RAISE EXCEPTION USING ERRCODE='40003', MESSAGE='fixture'; END $$");
            ddl.execute("CREATE CONSTRAINT TRIGGER fixture_unknown AFTER INSERT ON scan_run "
                    + "DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION fixture_unknown()");
        }
        var requests = new AtomicInteger();
        var body = ZenodoFixtures.numberedPage(902, 1, 1, null).toString();
        var server = ZenodoClientTest.serve(exchange -> {
            requests.incrementAndGet();
            ZenodoClientTest.reply(exchange, 200, body);
        });
        try {
            var console = console(server, writeWords());
            var task = execute(console, console.plan("ZENODO", "", START, END, ""));
            var step = task.steps().getFirst();
            assertEquals(ScanConsole.State.COMMIT_UNKNOWN, task.state());
            assertNull(step.result().added());
            assertNotNull(step.runId());
            assertEquals(step.runId(), console.get(task.id()).steps().getFirst().runId());
            assertEquals(1, requests.get());
            assertTrue(database.read().candidates().isEmpty());
        } finally { server.stop(0); }
    }

    /** 平台仍有候选时达到十页预算，所取数据可提交，但任务和来源显示有限覆盖。 */
    @Test void budgetLimitedIsNotComplete() throws Exception {
        database.importHistory(CandidateHistory.empty());
        var pages = new AtomicInteger();
        var server = ZenodoClientTest.serve(exchange -> {
            int page = pages.incrementAndGet();
            var body = ZenodoFixtures.numberedPage(3000 + page * 25, 25, 275,
                    "https://zenodo.org/api/records?page=" + (page + 1)).toString();
            ZenodoClientTest.reply(exchange, 200, body);
        });
        try {
            var console = console(server, writeWords());
            var task = execute(console, console.plan("ZENODO", "", START, END, ""));
            assertEquals(ScanConsole.State.LIMITED, task.state());
            var result = task.steps().getFirst().result();
            assertEquals(10, pages.get());
            assertEquals(10, result.attempts());
            assertEquals(250, result.added());
            assertEquals(250, database.read().candidates().size());
            assertTrue(result.limits().getFirst().contains("预算截断"));
        } finally { server.stop(0); }
    }

    /** 会话退出模拟重启。新连接不会继续未完成工作，能分别指出待确认和未扫描。 */
    @Test void restartDistinguishesInFlightAndWaiting() throws Exception {
        database.importHistory(CandidateHistory.empty());
        var server = ZenodoClientTest.serve(exchange -> fail("只测试接纳和重启，网络必须为空"));
        try {
            var console = console(server, writeWords());
            var plan = console.plan("ZENODO,DATACITE", "", START, END, "");
            var pending = console.prepare(UUID.randomUUID(), plan, "WEB_MANUAL");
            var ledger = new ScanConsoleStore(env);
            try (var session = ledger.accept(pending)) {
                assertEquals(ScanConsole.State.ACCEPTED, ledger.get(pending.id()).state());
                assertThrows(ScanConsoleStore.Busy.class,
                        () -> ledger.accept(console.prepare(UUID.randomUUID(), plan, "CLI_MANUAL")));
                ledger.update(session, new ScanConsole.Task(pending.id(), pending.triggerKind(), pending.acceptedAt(),
                        CLOCK.instant(), null, plan, List.of(
                        new ScanConsole.Step(ScanPlan.Source.ZENODO, "Zenodo", ScanConsole.State.RUNNING,
                                CLOCK.instant(), null, "original-run", null), pending.steps().getLast()), ScanConsole.State.RUNNING));
                assertEquals(ScanConsole.State.RUNNING, ledger.get(pending.id()).state());
            }
            var restarted = new ScanConsoleStore(env).get(pending.id());
            assertEquals(ScanConsole.State.COMMIT_UNKNOWN, restarted.state());
            assertEquals("original-run", restarted.steps().getFirst().runId());
            assertEquals(ScanConsole.State.NOT_RUN, restarted.steps().getLast().state());
            assertNull(restarted.endedAt());
        } finally { server.stop(0); }
    }

    /** 三个异构平台共享一个历史窗口。论文按首次提交入选，仓库依据各自字段；Hub 明确有限。 */
    @Test void paperAndRepositoryEventsKeepRealStartAndWindow() throws Exception {
        var atom = ArxivScanTest.xml().replace("code review.", "bench.")
                .replace("2026-12-01T02:00:00Z", "2026-12-04T14:00:00Z");
        var server = DataCiteFixtures.serve(exchange -> fail("本轮未选择 DataCite"));
        var requests = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var github = ResourceScannerTest.record(ResourceSource.GITHUB_REPOSITORY, 42)
                .put("created_at", "2026-12-01T00:00:00Z");
        var hub = ResourceScannerTest.record(ResourceSource.HF_DATASET, 43)
                .put("createdAt", "2026-12-01T00:00:00Z").put("lastModified", "2026-12-04T00:00:00Z");
        server.createContext("/atom", exchange -> {
            requests.add("arXiv");
            ZenodoClientTest.reply(exchange, 200, atom);
        });
        server.createContext("/github", exchange -> {
            assertNull(exchange.getRequestHeaders().getFirst("Authorization"));
            boolean pushed = exchange.getRequestURI().getQuery().contains("pushed:");
            requests.add(pushed ? "pushed" : "created");
            ZenodoClientTest.reply(exchange, 200, pushed ? "{\"items\":[],\"total_count\":0,\"incomplete_results\":false}"
                    : "{\"items\":[" + github + "],\"total_count\":1,\"incomplete_results\":false}");
        });
        server.createContext("/hub", exchange -> {
            assertNull(exchange.getRequestHeaders().getFirst("Authorization"));
            requests.add("Hub");
            ZenodoClientTest.reply(exchange, 200, "[" + hub + "]");
        });
        try {
            var uri = java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var words = Files.writeString(directory.resolve("bench"), "bench");
            var scanners = Map.of(ResourceSource.GITHUB_REPOSITORY, new ResourceScanner(ResourceSource.GITHUB_REPOSITORY,
                    uri.resolve("/github"), null, words, Duration.ZERO), ResourceSource.HF_DATASET,
                    new ResourceScanner(ResourceSource.HF_DATASET, uri.resolve("/hub"), null, words, Duration.ZERO));
            var papers = new PaperStore(env);
            var resources = new ResourceStore(env);
            var datasets = new SourcesScanCommand(new ZenodoSource(new ZenodoClient()), new DataCiteSource(new DataCiteClient()), words);
            var console = new ScanConsole(env, datasets, new PostgresHistoryStore(env),
                    new ArxivScan(uri.resolve("/atom"), directory.resolve("arxiv.lock"), words),
                    papers, scanners, resources, directory, CLOCK);
            var plan = console.plan("HUGGINGFACE,GITHUB,ARXIV", "", START, END, "");
            var task = execute(console, plan);
            assertEquals(List.of("arXiv", "created", "pushed", "Hub"), requests);
            assertEquals(List.of(ScanConsole.State.COMPLETE, ScanConsole.State.COMPLETE, ScanConsole.State.LIMITED),
                    task.steps().stream().map(ScanConsole.Step::state).toList());
            for (var step : task.steps()) {
                assertEquals(1, step.result().added(), step.label());
                assertEquals(CLOCK.instant(), step.startedAt());
            }
            assertTrue(task.steps().getLast().result().limits().getLast().contains("历史修改事件"));
            var paper = papers.recent().getFirst();
            assertEquals(END, paper.get("windowEnd"));
            assertEquals(CLOCK.instant().toString(), paper.get("startedAt"));
            for (var resource : resources.recent()) {
                assertEquals(END, resource.get("windowEnd"));
                assertEquals(CLOCK.instant().toString(), resource.get("started"));
            }
        } finally { server.stop(0); }
    }

    /** 通过生产 all JAR 运行预览，核对不携带 Web 类也能启动统一 CLI。 */
    @Test void packagedCliPreviewsCustomIntervalWithoutDatabase() throws Exception {
        var javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var jar = Path.of("target/research-radar-0.4.10.1-all.jar").toAbsolutePath().toString();
        var log = directory.resolve("cli-preview.json");
        var builder = new ProcessBuilder(javaExecutable, "-jar", jar, "--scan-console", "--preview", "--sources",
                "DATACITE,ARXIV", "--start", "2024-02-28T00:00:00Z", "--end", "2024-03-01T00:00:00Z")
                .directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().keySet().removeIf(key -> key.startsWith("RADAR_DB_"));
        var process = builder.start();
        try {
            assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, process.exitValue(), Files.readString(log));
            var plan = HistoryDatabase.JSON.readValue(log.toFile(), ScanPlan.class);
            assertEquals(Instant.parse("2024-03-01T00:00:00Z"), plan.window().end());
            assertEquals(List.of("DataCite", "arXiv"), plan.sources().stream().map(ScanPlan.Strategy::label).toList());
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    /** 真实 DDL 从模型 9 升级。制造表名冲突验证回滚，逐表比对旧模型内容。 */
    @Test void migrationPreservesEveryModelNineTable() throws Exception {
        database.importHistory(new CandidateHistoryStore(file).load());
        ResearchOpportunityIT.seed(env, directory);
        try (var sql = connection.createStatement()) {
            dropKnowledge();
            sql.execute("DROP TABLE scan_console_task");
            sql.execute("ALTER TABLE migration_state DROP CONSTRAINT migration_state_format_version_check");
            sql.execute("UPDATE migration_state SET format_version=9");
            sql.execute("ALTER TABLE migration_state ADD CHECK(format_version=9)");
            sql.execute("INSERT INTO scan_run(run_id,event,markdown) VALUES ('old','{}','旧简报')");
            var evaluations = new ResearchOpportunityStore(env);
            var evaluation = UUID.randomUUID();
            String evidence = "{\"resource\":\"candidate:0\",\"version\":\"fixture\"}";
            evaluations.begin(evaluation, new ResearchEvidence.Snapshot("candidate:0", "fixture", evidence,
                    Fingerprints.hex(evidence)), new LlmProvider.Choice(ProviderId.CHATGPT, "fixture", "fixture"));
            var evaluationBefore = evaluations.report(evaluation);
            var before = oldRows();
            assertEquals("P0049", assertThrows(SQLException.class, () -> new ScanConsoleStore(env).list(0)).getSQLState());
            sql.execute("CREATE TABLE scan_console_task(fixture integer)");
            assertThrows(SQLException.class, database::upgrade);
            try (var rows = sql.executeQuery("SELECT format_version,imported FROM migration_state")) {
                assertTrue(rows.next());
                assertEquals(9, rows.getInt(1));
                assertTrue(rows.getBoolean(2));
            }
            sql.execute("DROP TABLE scan_console_task");
            assertTrue(database.upgrade());
            assertFalse(database.upgrade());
            assertEquals(before, oldRows());
            assertEquals(evaluationBefore, evaluations.report(evaluation));
            assertEquals("旧简报", database.runs().get("old").markdown());
            assertTrue(new ScanConsoleStore(env).list(0).items().isEmpty());
        }
    }

    /** 收集每张旧业务表的完整有序内容，保持已导入标记另行验证。 */
    private Map<String, String> oldRows() throws Exception {
        var result = new java.util.TreeMap<String, String>();
        try (var query = connection.createStatement(); var rows = query.executeQuery("""
                SELECT tablename FROM pg_tables WHERE schemaname=current_schema()
                  AND tablename NOT IN ('scan_console_task','migration_state') AND left(tablename,3)<>'kb_'
                """)) {
            while (rows.next()) {
                String table = rows.getString(1);
                try (var read = connection.createStatement(); var value = read.executeQuery(
                        "SELECT jsonb_agg(to_jsonb(t) ORDER BY to_jsonb(t)) FROM " + table + " t")) {
                    assertTrue(value.next());
                    result.put(table, value.getString(1));
                }
            }
        }
        return result;
    }

    /** @return 与业务调用使用相同文件名和请求端点的隔离协调器 */
    private ScanConsole console(com.sun.net.httpserver.HttpServer server, Path words) {
        var uri = java.net.URI.create("http://127.0.0.1:" + server.getAddress().getPort());
        var datasets = new SourcesScanCommand(new ZenodoSource(ZenodoClientTest.client(server, Duration.ofSeconds(3))),
                new DataCiteSource(new DataCiteClient(uri.resolve("/dois"), Duration.ofSeconds(3))), words);
        return new ScanConsole(env, datasets, new PostgresHistoryStore(env), new ArxivScan(), new PaperStore(env),
                Map.of(), new ResourceStore(env), directory, CLOCK);
    }

    /** @return 临时词表路径 */
    private Path writeWords() throws Exception { return Files.writeString(directory.resolve("words"), "software engineering"); }

    /** 任务的接纳会话使用测试数据库，完成后连接释放。 */
    private static ScanConsole.Task execute(ScanConsole console, ScanPlan plan) throws Exception {
        var task = console.prepare(UUID.randomUUID(), plan, "CLI_MANUAL");
        try (var connection = console.accept(task)) { return console.execute(task, connection); }
    }
}
