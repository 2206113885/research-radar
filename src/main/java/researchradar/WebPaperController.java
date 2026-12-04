/* 论文 REST 适配器。HTTP 写边界由 WebLocalRequestFilter 统一执行。 */
package researchradar;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.http.ResponseEntity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 一个本机服务最多接纳一个活跃论文任务。网络、数据库工作在后台单线程完成。 */
@RestController
final class WebPaperController implements AutoCloseable {
    /** 数据库查询与持久化职责都交给仓库。 */
    private final PaperStore store;
    private final ArxivScan source;
    private final Clock clock;
    /** 旧入口与统一控制台竞争同一进程位置。 */
    private final ScanAdmission admission;
    /** 与本机写入过滤器使用同一启动开关，论文页面不依赖数据集词表是否可读。 */
    private final boolean enabled;
    /** 锁内接纳和发布终态，防止两次点击重复排队。 */
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private UUID active;
    private String failure = "";

    /** 注入时钟和来源供最终制品回环验收使用。 */
    WebPaperController(PaperStore store, ArxivScan source, Clock paperClock, ScanAdmission admission,
                      @Value("${radar.web.scan-enabled:false}") boolean enabled) {
        this.store = store;
        this.source = source;
        this.clock = paperClock;
        this.enabled = enabled;
        this.admission = admission;
    }

    /** @return 最高版本参与筛选和分页的论文列表，页号从零开始。 */
    @GetMapping("/api/v1/papers")
    PaperStore.Page list(@RequestParam org.springframework.util.MultiValueMap<String, String> params)
            throws SQLException, IOException {
        String base = WebController.parameter(params,"base","");
        String q = WebController.parameter(params, "q", "");
        String category = WebController.parameter(params, "category", "");
        String sort = WebController.parameter(params, "sort", "published");
        String page = WebController.parameter(params, "page", "0");
        String size = WebController.parameter(params, "size", "10");
        if (!base.isEmpty() && !base.matches(ArxivPaper.BASE_PATTERN) || q.codePointCount(0,q.length()) > 200 || q.indexOf(0) >= 0 ||
                !category.matches("[a-zA-Z0-9.-]{0,64}") || !List.of("published","updated").contains(sort))
            throw new WebCandidateQuery.InvalidParameter("请核对论文检索词、类别或排序参数");
        return store.list(q.strip(), category, sort.equals("updated"), WebService.number(page), WebService.pageSize(size),base);
    }

    /** 活跃标识来自进程，最近的成功与失败记录来自数据库。 */
    record Status(boolean scanEnabled, UUID active, String failure, List<Map<String,Object>> runs) {}

    /** @return 可在重启后继续查询的近期运行及本进程状态 */
    @GetMapping("/api/v1/paper-scans")
    synchronized Status status() throws SQLException, IOException { return new Status(enabled, active, failure, store.recent()); }

    /** 模型检查成功后才接纳。HTTP 请求不持有等待 arXiv 的工作线程。 */
    @PostMapping("/api/v1/paper-scans")
    synchronized ResponseEntity<?> submit() throws SQLException {
        if (active != null) return ResponseEntity.status(409).body(new WebDto.Error("SCAN_ACTIVE","已有论文扫描"));
        if (!admission.tryAcquire()) return ResponseEntity.status(409).body(new WebDto.Error("SCAN_ACTIVE", "已有活跃扫描"));
        try { store.ready(); }
        catch (SQLException | RuntimeException problem) { admission.release(); throw problem; }
        var id = UUID.randomUUID();
        active = id;
        failure = "";
        worker.submit(() -> execute(id));
        return ResponseEntity.accepted().body(Map.of("id", id));
    }

    /** 提交故障也可能发生于确认返回之前，用本轮 ID 引导查询而不重试写入。 */
    private void execute(UUID id) {
        String problem = "";
        try { store.scan(source, clock, id); }
        catch (Exception error) { problem = "论文运行 " + id + " 未获得提交确认，请核对运行记录"; }
        finally {
            synchronized (this) { failure = problem; active = null; admission.release(); }
        }
    }

    /** 容器停止时中断限速等待或在途采集，释放后台资源。 */
    @Override public void close() { worker.shutdownNow(); }
}
