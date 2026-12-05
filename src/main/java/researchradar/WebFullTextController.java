/* 本机论文详情与全文端点。控制器接纳单篇任务，JDBC、下载和解析交给后台线程。 */
package researchradar;

import java.io.IOException;
import java.sql.SQLException;
import java.util.concurrent.*;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 浏览器只提供版本身份，写入由公共回环过滤器检查开关、来源、空正文和控制头。 */
@RestController
@RequestMapping("/api/v1/paper-versions/{key}/{version}")
final class WebFullTextController implements AutoCloseable {
    /** 绑定当前数据库和私有文件目录的版本仓库。 */
    private final FullTextStore store;
    /** 与通用写入过滤器共用配置，供详情页显示当前权限。 */
    private final boolean enabled;
    /** 只接纳一个在途任务，读请求不等待其下载。 */
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    /** 本进程最多一个在途任务。状态只对同一身份显示，重启后从库内证据恢复。 */
    private volatile Task task;
    /** 活跃状态用于轮询，终态诊断与已提交证据分别表示。 */
    record Task(String id, int version, String stage, boolean active, Long elapsedMillis) {}
    /** 一个具体版本的同源 HTTP 投影。 */
    record View(FullTextStore.Detail detail, boolean enabled, Task task) {}

    /** 仓库拥有实际数据库及文件目录，控制器不接收路径参数。 */
    WebFullTextController(FullTextStore store,
            @org.springframework.beans.factory.annotation.Value("${radar.web.scan-enabled:false}") boolean enabled) {
        this.store = store;
        this.enabled = enabled;
    }

    /** 旧式编号的唯一分隔符用 ~ 表示，以免浏览器或 Servlet 重写编码斜线。 */
    static String identity(String key, int version) {
        String id = key.replace('~','/');
        if (!id.matches(ArxivPaper.BASE_PATTERN) || version < 1)
            throw new WebCandidateQuery.InvalidParameter("需要已保存的 arXiv 编号及正整数版本");
        return id;
    }

    /** GET 仅读取指定版本，不会排队或联网。 */
    @GetMapping
    View detail(@PathVariable("key") String key,@PathVariable("version") int v) throws SQLException,IOException {
        String id = identity(key,v);
        Task snapshot = task;
        return new View(store.detail(id,v),enabled,snapshot != null && snapshot.id().equals(id) && snapshot.version()==v ? snapshot : null);
    }

    /** 返回按页的证据，后续消费者可从响应核对具体文件及解析器。 */
    @GetMapping("/pages/{page}")
    FullTextStore.Page page(@PathVariable("key") String key,@PathVariable("version") int v,@PathVariable("page") int page)
            throws SQLException,IOException { return store.page(identity(key,v),v,page); }

    /** 只在数据库存在该版本且目标可信时接纳。并发点击收到冲突响应。 */
    @PostMapping
    synchronized ResponseEntity<?> submit(@PathVariable("key") String key,@PathVariable("version") int v)
            throws SQLException, IOException {
        String id = identity(key,v);
        if (task != null && task.active()) return ResponseEntity.status(409).body(new WebDto.Error("ACTIVE","已有全文任务"));
        var d = store.detail(id,v);
        if (!d.supported()) throw new SQLException("全文需要模型 4","P0043");
        if (d.verifiedPdfUrl()==null || !d.integrity().isEmpty())
            return ResponseEntity.status(409).body(new WebDto.Error("FULLTEXT_CONFLICT",
                    d.integrity().isEmpty() ? "该版本没有可信 PDF" : d.integrity()));
        var accepted = new Task(id,v,"正在获取",true,null);
        task = accepted;
        worker.submit(() -> execute(id,v));
        return ResponseEntity.accepted().body(accepted);
    }

    /** 完成后以数据库证据为准；未获得事务确认时引导重新核对。 */
    private void execute(String id,int v) {
        long started = System.nanoTime();
        String message = "";
        try { store.fetch(id,v,stage -> task = new Task(id,v,stage,true,null)); }
        catch (SQLException failure) { message = "全文数据库操作未确认，请核对缓存及数据库"; }
        catch (IOException | RuntimeException failure) { message = "全文处理失败，请核对缓存、版本和访问锁"; }
        finally { task = new Task(id,v,message,false,java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started)); }
    }

    /** 停机时中断工作，解析子进程由父任务负责终止。 */
    @Override public void close() { worker.shutdownNow(); }
}
