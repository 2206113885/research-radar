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

/** 一次批处理独占的记录器。历史与简报分别完成后才改变各自的状态。 */
final class ScanRun {
    /** 来源诊断直接保留计数和分页对象，失败页不会被当成已核验页。
     * @param status 成功、失败或未执行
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
    /** 业务历史、Markdown 各自的提交状态及定位信息。 */
    private String historyStatus = "未提交";
    private String reportStatus = "未发布";
    private String reportFile;
    /** 配置或文件操作诊断，网络错误按来源单独存放。 */
    String error;

    /** @param directory 运行产物目录
     * @param command 启动命令
     * @param clock 本次实际运行时钟 */
    ScanRun(Path directory, String command, Clock clock) {
        this.directory = directory.toAbsolutePath();
        this.command = command;
        this.clock = clock;
        started = clock.instant();
        id = started.toString().replace(':', '-') + "-" + UUID.randomUUID();
        for (var channel : DatasetCandidate.Channel.values())
            sources.put(channel.label, new Source("未执行", 0, 0, 0, 0, 0, null, null));
    }

    /** @param failure 锁、比较或原子保存阶段的异常 */
    void storageFailed(IOException failure) {
        historyStatus = failure instanceof HistoryRepository.UnconfirmedCommit ? "提交结果不确定" : "存储失败";
        error = failure.getMessage();
    }

    /** 接受已完成的提交；报告目录或写入失败仍保留提交计数。
     * @param store 负责按后端约定发布简报
     * @param result 同一次历史提交返回的结果
     * @param window 扫描采用的窗口
     * @param out 输出已完成的文件位置
     * @throws IOException 独立简报发布失败 */
    void publish(HistoryRepository store, HistoryComparison result, ScanWindow window, PrintStream out) throws IOException {
        historyStatus = "已提交";
        counts = result.counts();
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
        var record = new Log(id, command, started.toString(), clock.instant().toString(),
                window == null ? null : window.start().toString(), window == null ? null : window.end().toString(),
                keywords, sources, historyStatus, counts, reportStatus, reportFile, error);
        var path = directory.resolve("runs").resolve(id + ".json");
        try {
            writeNew(path, new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(record) + "\n");
            out.println("运行记录：" + path);
            return code;
        } catch (IOException failure) {
            err.printf("运行记录写入失败（%s）；历史%s，简报%s：%s%n", id, historyStatus, reportStatus, failure.getMessage());
            return 1;
        }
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
