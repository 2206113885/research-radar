/* MVC 写入适配器：本机调用者只可提交无参数的固定任务，状态查询独立于数据库运行详情。 */
package researchradar;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 先检查本机写入条件，再分配运行。自定义头要求浏览器跨源请求先经预检。 */
@RestController
@RequestMapping(value = "/api/v1/scans", produces = "application/json")
final class WebScanController {
    /** 容器内独有的登记簿。 */
    private final ScanTaskService tasks;
    /** 管理员在启动时显式启用。 */
    private final boolean enabled;

    /** @param tasks 后台服务 @param enabled 写入开关 @param address 配置的监听地址
     * @param forwarding 转发头策略，本机写入需要容器使用原始连接属性 */
    WebScanController(ScanTaskService tasks, @Value("${radar.web.scan-enabled:false}") boolean enabled,
                      @Value("${server.address:}") String address,
                      @Value("${server.forward-headers-strategy:none}") String forwarding) {
        if (enabled && (!"127.0.0.1".equals(address) || !"none".equalsIgnoreCase(forwarding)))
            throw new IllegalArgumentException("Web 扫描需要绑定 127.0.0.1 并关闭代理头转发");
        this.tasks = tasks;
        this.enabled = enabled;
    }

    /** @param runId 本轮唯一标识 @param state 接纳瞬间状态 @param statusPath 同源状态资源路径 */
    record Accepted(String runId, ScanStatus.State state, String statusPath) {}

    /** @param request 原始请求 @return 202 提供轮询地址；越界、冲突或关闭均无新任务
     * @throws IOException 无法确认未知长度的正文是否为空 */
    @PostMapping
    ResponseEntity<?> submit(HttpServletRequest request) throws IOException {
        if (!enabled || !trusted(request))
            return ResponseEntity.status(403).body(new WebDto.Error("WRITE_FORBIDDEN", "本机写入未获准"));
        long length = request.getContentLengthLong();
        if (request.getQueryString() != null || length > 0 || request.getHeader("Transfer-Encoding") != null
                || (length < 0 && request.getInputStream().read() != -1))
            return ResponseEntity.badRequest().body(new WebDto.Error("INVALID_PARAMETER", "扫描请求须无参数且正文为空"));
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

    /** 只信任实际回环连接及本端口的字面 IPv4 Host。允许无 Origin 的本机工具或同源页面。
     * @param request 容器接收的请求 @return 头字段须唯一且匹配固定值 */
    private static boolean trusted(HttpServletRequest request) {
        String address = "127.0.0.1";
        String host = address + ":" + request.getLocalPort();
        var hosts = Collections.list(request.getHeaders("Host"));
        if (request.getLocalPort() == 80 && hosts.equals(List.of(address))) host = address;
        var origins = Collections.list(request.getHeaders("Origin"));
        return address.equals(request.getRemoteAddr()) && address.equals(request.getLocalAddr())
                && hosts.equals(List.of(host))
                && (origins.isEmpty() || origins.equals(List.of("http://" + host)))
                && Collections.list(request.getHeaders("X-Radar-Scan")).equals(List.of("1"));
    }

    /** @param runId 本进程的任务标识 @return 任务快照，缺失由统一处理器返回 404 */
    @GetMapping("/{runId}")
    ScanStatus status(@PathVariable("runId") String runId) { return tasks.get(runId); }
}
