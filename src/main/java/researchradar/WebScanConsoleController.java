/* 统一扫描 REST 入口。GET 组装本机预览，POST 只接受预览编号并复用既有空请求边界。 */
package researchradar;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 有界预览和一个执行位置。历史读取直接使用持久账本，服务启动不执行历史任务。 */
@RestController
@RequestMapping(value = "/api/v1/scan-console", produces = "application/json")
final class WebScanConsoleController implements AutoCloseable {
    /** 固定预览容量及时效，浏览器确认时发送其 UUID，词表不再读取。 */
    private static final int MAX_PREVIEWS = 32;
    private static final Duration PREVIEW_TTL = Duration.ofMinutes(10);
    private final LinkedHashMap<UUID, Preview> previews = new LinkedHashMap<>();
    /** 同一服务的其他扫描入口不能与本控制台同时持有采集许可。 */
    private final ScanAdmission admission;
    private final ScanConsole console;
    private final Clock clock;
    private final boolean enabled;
    /** 取得采集许可才可交接任务。关闭时处理已经交接的工作。 */
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("radar-scan-console").factory());
    private volatile boolean closed;

    /** 注入 Web 边界的写开关及用于过期判断的 UTC 时钟。 */
    WebScanConsoleController(ScanConsole console, ScanAdmission admission, Clock clock,
                             @Value("${radar.web.scan-enabled:false}") boolean enabled) {
        this.console = console;
        this.admission = admission;
        this.clock = clock;
        this.enabled = enabled;
    }

    /** 预览编号仅在当前进程有效。计划和编号同时展示，提交后计划进入数据库。 */
    record Preview(UUID id, Instant expiresAt, boolean scanEnabled, ScanPlan plan) {}

    /** GET 只读取本机配置，先校验允许的参数再生成固定计划。 */
    @GetMapping("/preview")
    ResponseEntity<String> preview(@RequestParam MultiValueMap<String, String> params) throws IOException {
        var allowed = java.util.Set.of("sources", "days", "start", "end", "zone");
        if (!allowed.containsAll(params.keySet())) throw new WebCandidateQuery.InvalidParameter("包含不支持的查询参数");
        String[] values = new String[5];
        int i = 0;
        for (var field : java.util.List.of("sources", "days", "start", "end", "zone")) {
            var value = WebController.parameter(params, field, "");
            if (params.containsKey(field) && value.isBlank())
                throw new WebCandidateQuery.InvalidParameter("查询参数不能为空");
            if (value.length() > 120) throw new WebCandidateQuery.InvalidParameter("查询参数超过长度上限");
            values[i++] = value;
        }
        ScanPlan plan;
        try { plan = console.plan(values[0], values[1], values[2], values[3], values[4]); }
        catch (IllegalArgumentException invalid) { throw new WebCandidateQuery.InvalidParameter(invalid.getMessage()); }
        catch (IOException invalid) { throw new WebCandidateQuery.InvalidParameter("无法读取或验证所选来源的本地关键词配置"); }
        var preview = new Preview(UUID.randomUUID(), clock.instant().plus(PREVIEW_TTL), enabled, plan);
        synchronized (this) {
            previews.put(preview.id(), preview);
            if (previews.size() > MAX_PREVIEWS) previews.pollFirstEntry();
        }
        return json(200, preview);
    }

    /** @return SQL 分页的近期范围和结果，完整证据从详情读取 */
    @GetMapping
    ResponseEntity<String> history(@RequestParam(name = "page", defaultValue = "0") String page)
            throws SQLException, IOException {
        return json(200, console.list(WebService.number(page)));
    }

    /** @return 同一个持久主键下的源进度和精确查询策略 */
    @GetMapping("/{id}")
    ResponseEntity<String> task(@PathVariable("id") UUID id) throws SQLException, IOException {
        return json(200, console.get(id));
    }

    /** 一次确认只消耗对应预览。旧任务未退出或数据库未就绪时不发出请求。 */
    @PostMapping("/{id}")
    synchronized ResponseEntity<?> submit(@PathVariable("id") UUID id) throws SQLException, IOException {
        if (closed) return ResponseEntity.status(503).body(new WebDto.Error("CLOSING", "服务正在关闭"));
        var preview = previews.get(id);
        if (preview == null || !clock.instant().isBefore(preview.expiresAt())) {
            previews.remove(id);
            return ResponseEntity.status(409).body(new WebDto.Error("PREVIEW_EXPIRED", "请重新预览当前扫描范围"));
        }
        if (!admission.tryAcquire()) return busy();
        var accepted = console.prepare(id, preview.plan(), "WEB_MANUAL");
        java.sql.Connection connection;
        try { connection = console.accept(accepted); }
        catch (ScanConsoleStore.Busy busy) { admission.release(); return busy(); }
        catch (SQLException | IOException | RuntimeException failure) { admission.release(); throw failure; }
        previews.remove(id);
        worker.execute(() -> {
            try (connection) { if (!closed) console.execute(accepted, connection); }
            catch (SQLException | IOException failure) {
                // 账本保留最近一个确认的步骤。连接关闭后读取方会投影未执行或待确认。
            } finally { admission.release(); }
        });
        return json(202, Map.of("id", id));
    }

    /** @return 所有工作台入口统一的忙碌状态 */
    private static ResponseEntity<WebDto.Error> busy() {
        return ResponseEntity.status(409).body(new WebDto.Error("SCAN_ACTIVE", "已有活跃扫描"));
    }

    /** 账本与 API 使用相同的 ISO Instant 编码，并禁止缓存计划和状态。 */
    private static ResponseEntity<String> json(int status, Object value) throws IOException {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).cacheControl(CacheControl.noStore())
                .body(HistoryDatabase.JSON.writeValueAsString(value));
    }

    /** 终止服务器时先封住准入，再中断尚在等待平台的后台线程。 */
    @Override public synchronized void close() {
        closed = true;
        worker.shutdown();
        // 若任务刚交接，确保 finally 会关闭已预占的 JDBC 会话及释放许可。
        if (!worker.isTerminated()) {
            var pending = worker.shutdownNow();
            pending.forEach(Runnable::run);
        }
    }
}
