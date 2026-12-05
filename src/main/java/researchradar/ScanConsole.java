/* 统一采集用例：按计划逐来源运行，复用独立提交规则，保留每个来源的覆盖证据。 */
package researchradar;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import researchradar.filter.DatasetFilter;

/** CLI 与 Web 共用的协调器，不依赖 HTTP、模型服务、调度器和全文下载。 */
final class ScanConsole {
    /** 同一枚举用于来源和任务。源已提交但简报失败时也能明确表达部分成功。 */
    enum State { ACCEPTED, RUNNING, COMPLETE, LIMITED, PARTIAL, FAILED, COMMIT_UNKNOWN, NOT_RUN }

    /** 各来源在自己身份口径下分类，同一任务内不跨来源求和。
     * @param identity 可复核的 DOI、论文基础编号或仓库身份
     * @param summary 元数据标题或路径
     * @param kind 新增、重复、变化
     * @param link 工作台内可用的详情链接 */
    record Item(String identity, String summary, String kind, String link) {}

    /** 只有提交确认后提供身份计数。失败仍保留已访问的页和请求证据。 */
    record Result(int pages, int attempts, int received, Integer added, Integer repeated, Integer changed,
                  String history, String report, List<String> limits, List<String> requests,
                  List<String> responses, List<Item> items) {}

    /** 运行编号在源请求前写入账本，便于恢复时找到已有事件。 */
    record Step(ScanPlan.Source source, String label, State state, Instant startedAt, Instant endedAt,
                String runId, Result result) {
        /** 进程崩溃时没有终态确认。保留已经结束的步骤及预先登记的运行号。 */
        Step abandoned() {
            if (state == State.RUNNING)
                return new Step(source, label, State.COMMIT_UNKNOWN, startedAt, null, runId, null);
            if (state == State.ACCEPTED) return new Step(source, label, State.NOT_RUN, null, null, null, null);
            return this;
        }
    }

    /** 查询计划、接纳时间、执行时间和来源终态第一次并列进入账本。 */
    record Task(UUID id, String triggerKind, Instant acceptedAt, Instant startedAt, Instant endedAt,
                ScanPlan plan, List<Step> steps, State state) {
        /** 一次持久化只读取当前步骤的只读副本。 */
        Task { steps = List.copyOf(steps); }
    }

    /** @param items 最新接纳的记录排在前面 @param hasNext 是否存在下一页 */
    record History(List<Task> items, boolean hasNext) {}

    /** 稳定的业务依赖在 CLI 或 Spring 装配，测试可注入固定平台与时钟。 */
    private final ScanConsoleStore ledger;
    private final SourcesScanCommand datasets;
    private final PostgresHistoryStore history;
    private final ArxivScan arxiv;
    private final PaperStore papers;
    private final Map<ResourceSource, ResourceScanner> scanners;
    private final ResourceStore resources;
    private final Path directory;
    private final Clock clock;

    /** @param directory 与旧数据集命令共用的运行日志及简报目录 */
    ScanConsole(Map<String, String> env, SourcesScanCommand datasets, PostgresHistoryStore history,
                ArxivScan arxiv, PaperStore papers, Map<ResourceSource, ResourceScanner> scanners,
                ResourceStore resources, Path directory, Clock clock) {
        ledger = new ScanConsoleStore(env);
        this.datasets = datasets;
        this.history = history;
        this.arxiv = arxiv;
        this.papers = papers;
        this.scanners = Map.copyOf(scanners);
        this.resources = resources;
        this.directory = directory;
        this.clock = clock;
    }

    /** 在本机固定真实词表和查询参数，预览不使用平台或模型网络。 */
    ScanPlan plan(String sources, String days, String start, String end, String zone) throws IOException {
        return ScanPlan.prepare(sources, days, start, end, zone, clock, datasets, arxiv, scanners);
    }

    /** @return 尚未发出任何采集请求的任务，每个来源预留一个位置 */
    Task prepare(UUID id, ScanPlan plan, String trigger) {
        return new Task(id, trigger, clock.instant(), null, null, plan, plan.sources().stream()
                .map(s -> new Step(s.source(), s.label(), State.ACCEPTED, null, null, null, null)).toList(), State.ACCEPTED);
    }

    /** @return 已记录接纳且持有数据库会话锁的连接，执行者负责关闭 */
    Connection accept(Task task) throws SQLException, IOException { return ledger.accept(task); }

    /** @return 数据库持久化历史，跨进程可查询 */
    History list(int page) throws SQLException, IOException { return ledger.list(page); }

    /** @return 指定任务及详细来源结果 */
    Task get(UUID id) throws SQLException, IOException { return ledger.get(id); }

    /** 逐来源执行。历史提交后先登记当前来源的结果，再接触下一个平台。 */
    Task execute(Task task, Connection connection) throws SQLException, IOException {
        Instant started = clock.instant();
        var steps = new ArrayList<>(task.steps());
        ledger.update(connection, progress(task, started, null, steps));
        for (int i = 0; i < steps.size(); i++) {
            if (Thread.currentThread().isInterrupted()) {
                steps.replaceAll(Step::abandoned);
                break;
            }
            var strategy = task.plan().sources().get(i);
            var datasetRun = strategy.source().dataset() ? new ScanRun(directory, "scan-console", clock, true) : null;
            Instant sourceStarted = datasetRun == null ? clock.instant() : datasetRun.started;
            String runId = datasetRun == null ? UUID.randomUUID().toString() : datasetRun.id;
            var running = new Step(strategy.source(), strategy.label(), State.RUNNING, sourceStarted, null, runId, null);
            steps.set(i, running);
            ledger.update(connection, progress(task, started, null, steps));
            try {
                steps.set(i, scan(strategy, task.plan().window(), running, datasetRun));
            } catch (RuntimeException failure) {
                // 意外异常发生时保留预登记运行号。后续独立来源仍可执行。
                steps.set(i, finish(running, State.COMMIT_UNKNOWN, null));
            }
            ledger.update(connection, progress(task, started, null, steps));
        }
        var finished = progress(task, started, clock.instant(), steps);
        ledger.update(connection, finished);
        return finished;
    }

    /** 合并来源状态，任何提交不确定性优先显示。完整只表示实际平台查询口径。 */
    static State state(Instant started, Instant ended, boolean live, List<Step> steps) {
        if (ended == null && live) return started == null ? State.ACCEPTED : State.RUNNING;
        if (steps.stream().anyMatch(step -> step.state() == State.COMMIT_UNKNOWN)) return State.COMMIT_UNKNOWN;
        long done = steps.stream().filter(step -> step.state() == State.COMPLETE || step.state() == State.LIMITED
                || step.state() == State.PARTIAL).count();
        if (done == 0) return State.FAILED;
        if (ended == null) return State.PARTIAL;
        if (done < steps.size() || steps.stream().anyMatch(step -> step.state() == State.PARTIAL)) return State.PARTIAL;
        return steps.stream().anyMatch(step -> step.state() == State.LIMITED) ? State.LIMITED : State.COMPLETE;
    }

    /** @return 供账本原子替换的当前任务 */
    private static Task progress(Task task, Instant started, Instant ended, List<Step> steps) {
        return new Task(task.id(), task.triggerKind(), task.acceptedAt(), started, ended, task.plan(), steps,
                state(started, ended, true, steps));
    }

    /** 适配各业务结果。失败不妨碍独立来源，明确提交计数不因产物故障丢失。 */
    private Step scan(ScanPlan.Strategy strategy, ScanWindow window, Step step, ScanRun datasetRun) {
        if (datasetRun != null) return dataset(strategy, window, step, datasetRun);
        if (strategy.source() == ScanPlan.Source.ARXIV) return paper(strategy, window, step);
        return resource(strategy, window, step);
    }

    /** 单独提交单来源的 DOI 发现。原有双源入口继续一次比较并一次提交。 */
    private Step dataset(ScanPlan.Strategy strategy, ScanWindow window, Step step, ScanRun run) {
        var source = strategy.source() == ScanPlan.Source.ZENODO ? datasets.first() : datasets.second();
        var config = new KeywordConfig(strategy.bundled() ? "内置词表" : "本地词表", strategy.bundled(),
                DatasetFilter.forKeywords(strategy.keywords()));
        try (var quiet = new PrintStream(OutputStream.nullOutputStream())) {
            datasets.scanOne(source, config, window, clock, history, run, quiet);
        } catch (RuntimeException failure) {
            run.unexpected();
        }
        var status = run.status();
        var observed = status.sources().get(strategy.label());
        var counts = status.counts();
        var limits = new ArrayList<String>();
        if (observed.coverage() != null) {
            var coverage = observed.coverage();
            limits.add(coverage.status() + " · " + coverage.reason() + " · 平台总数 " + coverage.platformTotal()
                    + " · 不同记录 ID " + coverage.distinctIds());
        }
        if (observed.valid() < observed.received()) limits.add("存在未能通过范围或元数据校验的记录");
        if (observed.error() != null) limits.add(observed.error());
        if (status.state() == ScanStatus.State.PARTIAL) limits.add("历史已提交，另请核对简报和运行日志");
        if (status.state() == ScanStatus.State.FAILED && observed.error() == null)
            limits.add("来源未确认提交，失败阶段 " + status.stage());
        boolean complete = observed.coverage() != null && observed.coverage().status().startsWith("完整分页")
                && observed.valid() == observed.received();
        var items = run.consoleChanges.stream().map(change -> {
            var first = change.group().rows().getFirst().row();
            var position = run.consolePositions.get(change.group().identity());
            return new Item(CandidateHistoryReport.name(change.group().identity()), first.titles().getFirst(),
                    change.added() ? "新增" : change.unchanged() ? "重复" : "变化",
                    position == null ? null : "/candidates/" + position);
        }).toList();
        var result = new Result(observed.pages(), observed.attempts(), observed.received(),
                counts == null ? null : counts.added(), counts == null ? null : counts.duplicates() + counts.trackedConfirmed(),
                counts == null ? null : counts.changed() + counts.trackedChanged(), status.historyStatus(), status.reportStatus(),
                limits, run.consoleRequests, List.of(), items);
        return finish(step, switch (status.state()) {
            case SUCCEEDED -> complete ? State.COMPLETE : State.LIMITED;
            case PARTIAL -> State.PARTIAL;
            case FAILED -> State.FAILED;
            default -> State.COMMIT_UNKNOWN;
        }, result);
    }

    /** 论文按基础身份归类，并纳入同版本的元数据更新。旧事件继续保留版本观察明细。 */
    private Step paper(ScanPlan.Strategy strategy, ScanWindow window, Step step) {
        var evidence = new ArxivScan.Evidence(UUID.fromString(step.runId()), window, step.startedAt());
        State state;
        boolean committed = false;
        String problem = "";
        try {
            papers.scan(arxiv, clock, window, evidence, strategy.keywords());
            committed = true;
            state = evidence.outcome.equals("采集失败") ? State.FAILED
                    : evidence.coverageComplete ? State.COMPLETE : State.LIMITED;
        } catch (ScanCommit.Unconfirmed uncertain) {
            state = State.COMMIT_UNKNOWN;
        } catch (SQLException | IOException failure) {
            state = State.FAILED;
            problem = "数据库保存失败";
        }
        var updated = evidence.versionObservations.stream().filter(v -> "同版本元数据更新".equals(v.kind()))
                .map(ArxivScan.VersionObservation::baseId).collect(java.util.stream.Collectors.toSet());
        var items = !committed ? List.<Item>of() : evidence.discoveries.stream().map(d -> new Item(d.baseId(),
                "版本 " + d.versions(), switch (d.kind()) {
                    case "首次发现" -> "新增";
                    case "版本变化" -> "变化";
                    default -> updated.contains(d.baseId()) ? "变化" : "重复";
                }, "/papers/" + d.baseId().replace('/', '~') + "/" + d.versions().stream().max(Integer::compareTo).orElseThrow())).toList();
        var limits = new ArrayList<String>();
        if (!problem.isEmpty()) limits.add(problem);
        if (!evidence.reason.isEmpty()) limits.add("采集失败".equals(evidence.outcome)
                ? RequestBudget.publicFailure(evidence.reason) : evidence.reason);
        if (evidence.platformTotal != null) limits.add("平台总数 " + evidence.platformTotal + " · 已核对位置 "
                + evidence.visitedPositions + " · 尚余 " + (evidence.remainingPositions == null ? "未知" : evidence.remainingPositions));
        return finish(step, state, new Result(evidence.pages.size(), evidence.requests.size(),
                evidence.visitedPositions, count(items, "新增", state), count(items, "重复", state),
                count(items, "变化", state), historyText(committed, state), "", limits,
                evidence.requests.stream().map(uri -> java.net.URI.create(uri).getRawQuery()).toList(), List.of(), items));
    }

    /** GitHub 和 Hub 各保存原有仓库观察。Hub 无完整历史事件入口，永久标明有限覆盖。 */
    private Step resource(ScanPlan.Strategy strategy, ScanWindow window, Step step) {
        var source = strategy.source().resource();
        var run = scanners.get(source).collect(new ResourceScanner.Run(UUID.fromString(step.runId()), source, window,
                step.startedAt()), window, strategy.keywords());
        State state;
        boolean committed = false;
        var limits = new ArrayList<>(run.limits);
        if (!run.reason.isEmpty()) limits.add(run.reason);
        try {
            resources.save(run, clock);
            committed = true;
            state = run.outcome.equals("失败") ? State.FAILED
                    : run.outcome.equals("有限覆盖") || source == ResourceSource.HF_DATASET ? State.LIMITED : State.COMPLETE;
        } catch (ScanCommit.Unconfirmed uncertain) {
            state = State.COMMIT_UNKNOWN;
        } catch (SQLException | IOException failure) {
            limits.add("数据库保存失败");
            state = State.FAILED;
        }
        if (source == ResourceSource.HF_DATASET) limits.add(strategy.limitation());
        return finish(step, state, new Result(run.pages.size(), run.requests.size(), run.visited,
                count(run.items, "新增", state), count(run.items, "重复", state), count(run.items, "变化", state),
                historyText(committed, state), "", limits, run.requests, run.statuses, committed ? run.items : List.of()));
    }

    /** 只有成功提交的业务身份统计才可显示，页面可区分零和未知。 */
    private static Integer count(List<Item> items, String kind, State state) {
        if (state == State.FAILED || state == State.COMMIT_UNKNOWN) return null;
        return (int) items.stream().filter(item -> item.kind().equals(kind)).count();
    }

    /** @return 失败事件与业务历史提交的分别确认结果 */
    private static String historyText(boolean committed, State state) {
        if (state == State.COMMIT_UNKNOWN) return "提交结果待确认";
        if (!committed) return "未提交";
        return state == State.FAILED ? "仅已保存失败事件" : "已提交";
    }

    /** @return 具有实际结束时刻的同一来源记录 */
    private Step finish(Step step, State state, Result result) {
        return new Step(step.source(), step.label(), state, step.startedAt(), clock.instant(), step.runId(), result);
    }
}
