/* 资源工作台 REST 入口。所有写请求先经过现有本机过滤器，双平台共享一个后台位置。 */
package researchradar;

import java.io.IOException;
import java.sql.SQLException;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

/** 串行接纳任务、返回状态和只读分页；业务比较由 ResourceStore 完成。 */
@RestController
final class WebResourceController implements AutoCloseable {
    /** 进程级只读配置；来源集合在 Spring 启动时按枚举绑定。 */
    private final ResourceStore store;
    private final Map<ResourceSource,ResourceScanner> sources;
    private final Clock clock;
    /** 旧入口与统一控制台竞争同一进程位置。 */
    private final ScanAdmission admission;
    private final boolean enabled;
    /** 只在取得 active 位置后提交工作，线程池没有业务排队。 */
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    /** 进程任务占位与最终诊断均在同一个监视器下读写。 */
    private UUID active;
    private String failure = "";

    /** @param store 读写同一项目 schema 的仓库 @param scanners 两项固定来源
     * @param clock 查询与观察时钟 @param enabled 与本机写入过滤器一致的开关 */
    WebResourceController(ResourceStore store, ResourceSources scanners, Clock clock, ScanAdmission admission,
                          @Value("${radar.web.scan-enabled:false}") boolean enabled) {
        this.store = store;
        this.sources = scanners.sources();
        this.clock = clock;
        this.enabled = enabled;
        this.admission = admission;
    }

    /** 注入按枚举绑定的固定来源集合，浏览器只能选择平台。 */
    record ResourceSources(Map<ResourceSource,ResourceScanner> sources) {
        ResourceSources { sources = Map.copyOf(sources); }
    }

    /** 在 SQL 内执行来源、关键词、时间排序和分页。 */
    @GetMapping("/api/v1/resources")
    ResourceStore.Page list(@RequestParam MultiValueMap<String,String> params) throws SQLException {
        String q = WebController.parameter(params,"q","");
        String source = WebController.parameter(params,"source","");
        String sort = WebController.parameter(params,"sort","modified");
        if (q.length() > 200 || q.indexOf(0) >= 0 || !List.of("","GITHUB_REPOSITORY","HF_DATASET").contains(source)
                || !List.of("created","modified").contains(sort)) throw new WebCandidateQuery.InvalidParameter("资源检索参数无效");
        return store.list(source,q.strip(),sort.equals("created"),WebService.number(WebController.parameter(params,"page","0")),
                WebService.pageSize(WebController.parameter(params,"size","10")));
    }

    /** 详情和观察记录按内部数字身份定位。 */
    @GetMapping("/api/v1/resources/{id}")
    Map<String,Object> detail(@PathVariable("id") long id,@RequestParam(name="page",defaultValue="0") String page,
                              @RequestParam(name="observation",required=false) String observation) throws SQLException,IOException {
        return store.detail(id,WebService.number(page),observation==null?null:KnowledgeTarget.number(observation));
    }

    /** 数据库中的历史事件与进程内的当前任务分别返回。 */
    record Status(boolean scanEnabled, UUID active, String failure, List<Map<String,Object>> runs) {}
    /** @return 锁内的活动运行号、启用状态和数据库最近事件 */
    @GetMapping("/api/v1/resource-scans")
    synchronized Status status() throws SQLException,IOException { return new Status(enabled,active,failure,store.recent()); }

    /** 只允许两个固定来源；模型缺失或已有任务时不开始采集。 */
    @PostMapping("/api/v1/resource-scans/{slug}")
    synchronized ResponseEntity<?> submit(@PathVariable("slug") String slug) throws SQLException {
        var source = Arrays.stream(ResourceSource.values()).filter(s -> s.slug.equals(slug)).findFirst().orElseThrow();
        if (active != null) return ResponseEntity.status(409).body(new WebDto.Error("SCAN_ACTIVE","已有资源扫描"));
        if (!admission.tryAcquire()) return ResponseEntity.status(409).body(new WebDto.Error("SCAN_ACTIVE", "已有活跃扫描"));
        try { store.ready(); }
        catch (SQLException | RuntimeException problem) { admission.release(); throw problem; }
        var id = UUID.randomUUID();
        active = id;
        failure = "";
        worker.submit(() -> execute(id,source));
        return ResponseEntity.accepted().body(Map.of("id",id));
    }

    /** 不自动重发不确定的写入，运行号可以交叉核对。 */
    private void execute(UUID id,ResourceSource source) {
        String issue = "";
        try { store.scan(sources.get(source),clock,id); }
        catch (Exception problem) { issue = "运行 " + id + " 未获得数据库提交确认"; }
        finally { synchronized (this) { active = null; failure = issue; admission.release(); } }
    }

    /** 容器停止时中断限速等待及在途请求。 */
    @Override public void close() { worker.shutdownNow(); }
}
