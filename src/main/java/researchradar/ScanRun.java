/* 正式扫描日志：从命令、请求预算和锁内比较结果汇集一次运行的证据。 */
package researchradar;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import researchradar.ScanStatus.Stage;
import researchradar.ScanStatus.State;

/** 一次批处理独占的记录器。历史与简报分别完成后才改变各自的状态。 */
final class ScanRun {
    /** 来源诊断直接保留计数和分页对象，失败页不会被当成已核验页。
     * @param status 成功、失败、采集中或未执行
     * @param pages 已实际发送的逻辑页数
     * @param attempts 含重试的 GET 次数
     * @param retries 额外 GET 次数
     * @param received 已核验页中的原始行数
     * @param valid 其中通过逐条校验的行数
     * @param coverage 分页结束依据，未执行时为空
     * @param error 本来源的失败原因 */
    record Source(String status, int pages, int attempts, int retries, int received, int valid,
                  Pagination.Coverage coverage, String error) {
        /** @return 只有通过完整批次校验的来源可以贡献分组 */
        boolean succeeded() { return "成功".equals(status); }
    }

    /** JSON 只包含本轮诊断和提交计数。未提交时 counts 为 null，历史总量未知。 */
    private record Log(String runId, String command, String startedAt, String endedAt, String windowStart, String windowEnd,
                       List<String> keywords, Map<String, Source> sources, String historyStatus,
                       HistoryComparison.Counts counts, String reportStatus, String reportFile, String error) {}

    /** 路径与 JSON 记录共用同一标识，固定时钟测试下 UUID 仍可区分每次运行。 */
    final String id;
    /** 真实运行时钟，独立于可重放的查询窗口。 */
    private final Clock clock;
    /** 启动时立即保存，结束时单独读取时钟。 */
    final Instant started;
    /** 两种后端均在这个目录发布运行记录与简报。 */
    private final Path directory;
    /** 启动命令，用来区分 JSON 和数据库扫描的证据。 */
    private final String command;
    /** 保留来源执行顺序，中断后未发请求的端点保留未执行状态。 */
    final Map<String, Source> sources = new LinkedHashMap<>();
    /** 成功加载的词表；配置失败时没有启用词。 */
    List<String> keywords = List.of();
    /** 保存成功才能对外报告比较计数。 */
    private HistoryComparison.Counts counts;
    /** 单源控制台读取锁内分类结果，为重复和变化的身份提供明细。 */
    List<HistoryComparison.Change> consoleChanges = List.of();
    /** 提交时的组位置是候选详情的稳定键，避免在网页用题名推测历史身份。 */
    Map<CandidateGroups.Identity,Integer> consolePositions = Map.of();
    /** 仅统一账本保留每次实际尝试的 GET 参数。 */
    final List<String> consoleRequests = new java.util.ArrayList<>();
    /** 业务历史、Markdown 各自的提交状态及定位信息。 */
    private String historyStatus = "未提交";
    private String reportStatus = "未发布";
    private String reportFile;
    /** 配置或文件操作诊断，网络错误按来源单独存放。 */
    String error;

    /** 仅写线程修改以下步骤与状态。读线程只接触 volatile 发布的不可变快照。 */
    private Stage stage = Stage.ACCEPTANCE;
    private Stage failureStage;
    private String logStatus = "未发布";
    private volatile ScanStatus snapshot;
    /** Web 运行记录只保留稳定的阶段诊断，避免 JDBC、网络或文件异常原文进入日志。 */
    private final boolean sanitizeDiagnostics;

    /** @param directory 运行产物目录
     * @param command 启动命令
     * @param clock 本次实际运行时钟 */
    ScanRun(Path directory, String command, Clock clock) {
        this(directory, command, clock, false);
    }

    /** @param directory 产物根目录 @param command 启动入口 @param clock 实际时钟
     * @param sanitizeDiagnostics 是否过滤异常细节（本机 Web 服务启用） */
    ScanRun(Path directory, String command, Clock clock, boolean sanitizeDiagnostics) {
        this.sanitizeDiagnostics = sanitizeDiagnostics;
        this.directory = directory.toAbsolutePath();
        this.command = command;
        this.clock = clock;
        started = clock.instant();
        id = started.toString().replace(':', '-') + "-" + UUID.randomUUID();
        for (var channel : DatasetCandidate.Channel.values())
            sources.put(channel.label, new Source("未执行", 0, 0, 0, 0, 0, null, null));
        snapshot = snapshot(State.ACCEPTED, null);
    }

    /** @return 已安全发布的完整值，读取者不接触正在修改的来源表 */
    ScanStatus status() { return snapshot; }

    /** @param next 即将执行的步骤，顺带公布前一步已经取得的证据 */
    void step(Stage next) {
        stage = next;
        if (next == Stage.STORAGE) historyStatus = "提交中";
        snapshot = snapshot(State.RUNNING, null);
    }

    /** @param channel 即将请求的来源；已经发出请求的页级计数在整批返回时公布 */
    void collecting(String channel) {
        sources.put(channel, new Source("采集中", 0, 0, 0, 0, 0, null, null));
        step(Stage.COLLECTION);
    }

    /** @param channel 平台名 @param source 同一页批次的完整结果 */
    void collected(String channel, Source source) {
        if (sanitizeDiagnostics && source.error() != null) {
            source = new Source(source.status(), source.pages(), source.attempts(), source.retries(),
                    source.received(), source.valid(), source.coverage(), "scan-console".equals(command)
                            ? RequestBudget.publicFailure(source.error()) : "来源采集失败");
        }
        sources.put(channel, source);
        step(Stage.COLLECTION);
    }

    /** @param failed 首个故障步骤 @param message CLI 诊断原文，Web 日志只保存步骤名 */
    void failed(Stage failed, String message) {
        if (failureStage == null) failureStage = failed;
        String detail = sanitizeDiagnostics ? "步骤失败 " + failed : message;
        error = error == null ? detail : error + "；" + detail;
    }

    /** @param state 执行状态 @param end 终态时刻 @return 从工作线程复制出来的不可变视图 */
    private ScanStatus snapshot(State state, Instant end) {
        return new ScanStatus(id, state, end == null || failureStage == null ? stage : failureStage, started, end,
                sources, historyStatus, counts, reportStatus, logStatus);
    }

    /** @param failure 锁、比较或原子保存阶段的异常 */
    void storageFailed(IOException failure) {
        historyStatus = failure instanceof HistoryRepository.UnconfirmedCommit ? "提交结果不确定" : "存储失败";
        failed(Stage.STORAGE, failure.getMessage());
    }

    /** @param result 已收到成功确认的比较结果；随后即使格式化或发布出错也保留提交事实 */
    void committed(HistoryComparison result) {
        historyStatus = "已提交";
        counts = result.counts();
        if (sources.size() == 1) {
            consoleChanges = result.changes();
            var positions = new java.util.HashMap<CandidateGroups.Identity,Integer>();
            var entries = result.history().candidates();
            for (int i = 0; i < entries.size(); i++) positions.put(entries.get(i).identity(), i);
            consolePositions = Map.copyOf(positions);
        }
        step(Stage.REPORT);
    }

    /** 接受已完成的提交；报告目录或写入失败仍保留提交计数。
     * @param store 负责按后端约定发布简报
     * @param result 同一次历史提交返回的结果
     * @param window 扫描采用的窗口
     * @param out 输出已完成的文件位置
     * @throws IOException 独立简报发布失败 */
    void publish(HistoryRepository store, HistoryComparison result, ScanWindow window, PrintStream out) throws IOException {
        var path = directory.resolve("reports").resolve(id + ".md");
        reportStatus = "发布失败";
        try {
            store.publish(path, this, window, result);
        } catch (HistoryRepository.UnconfirmedPublication failure) {
            reportStatus = "文件已核验，数据库发布状态待核对";
            reportFile = "reports/" + path.getFileName();
            throw failure;
        }
        reportStatus = "已发布";
        reportFile = "reports/" + path.getFileName();
        out.println("科研简报：" + path);
    }

    /** 最后发布运行日志。日志本身失败须在独立错误流中告知已有的副作用。
     * @param window 本次生效窗口，配置无效时为空
     * @param code 核心扫描的退出码
     * @param out 输出文件位置
     * @param err 最后一次写入失败的诊断
     * @return 任一必要产物失败均返回非零 */
    int finish(ScanWindow window, int code, PrintStream out, PrintStream err) {
        step(Stage.LOG);
        var record = new Log(id, command, started.toString(), clock.instant().toString(),
                window == null ? null : window.start().toString(), window == null ? null : window.end().toString(),
                keywords, sources, historyStatus, counts, reportStatus, reportFile, error);
        var path = directory.resolve("runs").resolve(id + ".json");
        try {
            writeNew(path, new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(record) + "\n");
            out.println("运行记录：" + path);
            logStatus = "已发布";
        } catch (IOException failure) {
            logStatus = "发布失败";
            failed(Stage.LOG, "运行记录写入失败");
            code = 1;
            err.printf("运行记录写入失败（%s）；历史%s，简报%s：%s%n", id, historyStatus, reportStatus, failure.getMessage());
        }
        complete();
        return code;
    }

    /** 未预料的运行时异常仍需释放资格。在存储调用未返回时只能报告结果未知。 */
    void unexpected() {
        if (stage == Stage.STORAGE && historyStatus.equals("提交中")) historyStatus = "提交结果不确定";
        failed(stage, "扫描意外终止");
        complete();
    }

    /** 从已记录的副作用判定终态；退出码只用于 CLI。 */
    private void complete() {
        State state;
        if (historyStatus.equals("提交结果不确定")) state = State.COMMIT_UNKNOWN;
        else if (failureStage == null) state = State.SUCCEEDED;
        else if (historyStatus.equals("已提交")) state = State.PARTIAL;
        else state = State.FAILED;
        stage = Stage.COMPLETE;
        snapshot = snapshot(state, clock.instant());
    }

    /** 完整 UTF-8 文件在同目录写完后才移动到独有名称；移动时禁止替换已有文件。
     * @param target 本轮产物路径
     * @param content 完整文本
     * @throws IOException 建目录、写入或移动失败 */
    static void writeNew(Path target, String content) throws IOException {
        Files.createDirectories(target.getParent());
        var temp = Files.createTempFile(target.getParent(), ".scan-", ".tmp");
        try {
            Files.writeString(temp, content);
            Files.move(temp, target);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
