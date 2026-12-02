/* MVC 写入适配器：本机调用者只可提交无参数的固定任务，状态查询独立于数据库运行详情。 */
package researchradar;

import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 过滤器放行后分配运行，对外提供接纳结果、单项状态与登记簿快照。 */
@RestController
@RequestMapping(value = "/api/v1/scans", produces = "application/json")
final class WebScanController {
    /** 容器内独有的登记簿。 */
    private final ScanTaskService tasks;
    /** @param tasks 当前进程的任务登记簿 */
    WebScanController(ScanTaskService tasks) { this.tasks = tasks; }

    /** @return 当前活跃任务与按完成时间倒序保留的终态 */
    @GetMapping
    ScanTaskService.Tasks list() { return tasks.list(); }

    /** @param runId 本轮唯一标识 @param state 接纳瞬间状态 @param statusPath 同源状态资源路径 */
    record Accepted(String runId, ScanStatus.State state, String statusPath) {}

    /** @return 202 提供轮询地址；并发冲突或关闭时不接纳任务 */
    @PostMapping
    ResponseEntity<?> submit() {
        try {
            var status = tasks.submit();
            String path = "/api/v1/scans/" + status.runId();
            return ResponseEntity.accepted().location(URI.create(path))
                    .body(new Accepted(status.runId(), status.state(), path));
        } catch (ScanTaskService.Unavailable busy) {
            return busy.closing ? ResponseEntity.status(503).body(new WebDto.Error("CLOSING", "服务正在关闭"))
                    : ResponseEntity.status(409).body(new WebDto.Error("SCAN_ACTIVE", "已有活跃扫描"));
        }
    }

    /** @param runId 本进程的任务标识 @return 任务快照，缺失由统一处理器返回 404 */
    @GetMapping("/{runId}")
    ScanStatus status(@PathVariable("runId") String runId) { return tasks.get(runId); }
}
