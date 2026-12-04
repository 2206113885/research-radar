/* Web 入口保护：容器把请求交给 MVC 路由之前，统一检查实际连接、浏览器来源及写入意图。 */
package researchradar;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** 所有路由复用同一 Servlet 过滤器。先于表单解析检查空正文，避免控制器之间遗漏边界。 */
@Order(Ordered.HIGHEST_PRECEDENCE)
final class WebLocalRequestFilter extends OncePerRequestFilter {
    /** 进程启动时确定的写开关，GET 无需开启。 */
    private final boolean enabled;
    /** 与 MVC 一致的 JSON 编码器，用于未进入控制器的请求。 */
    private final JsonMapper json;

    /** @param enabled 允许写入 @param address 配置的监听地址 @param forwarding 代理头策略
     * @param json 错误编码器 @throws IllegalArgumentException 服务配置无法保证直接回环连接 */
    WebLocalRequestFilter(@Value("${radar.web.scan-enabled:false}") boolean enabled,
                       @Value("${server.address:}") String address,
                       @Value("${server.forward-headers-strategy:none}") String forwarding, JsonMapper json) {
        if (!"127.0.0.1".equals(address) || !"none".equalsIgnoreCase(forwarding))
            throw new IllegalArgumentException("本机 API 需要绑定 127.0.0.1 并关闭代理头转发");
        this.enabled = enabled;
        this.json = json;
    }

    /** 先验证 TCP 两端和唯一 Host，再按同源规则检查可选 Origin。只有 POST 可触发业务写入。 */
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                             FilterChain chain) throws ServletException, IOException {
        // 同源策略覆盖页面与错误响应；拒绝框架嵌入、插件和内联脚本。
        response.setHeader("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self'; "
                + "connect-src 'self'; img-src 'self'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
        response.setHeader("X-Content-Type-Options", "nosniff");
        String ip = "127.0.0.1";
        int port = request.getLocalPort();
        var hosts = Collections.list(request.getHeaders("Host"));
        var origins = Collections.list(request.getHeaders("Origin"));
        boolean hostMatches = hosts.equals(List.of(ip + ":" + port)) || (port == 80 && hosts.equals(List.of(ip)));
        String origin = "http://" + ip + (port == 80 ? "" : ":" + port);
        boolean originMatches = origins.isEmpty() || origins.equals(List.of(origin))
                || (port == 80 && origins.equals(List.of("http://" + ip + ":80")));
        boolean write = "POST".equals(request.getMethod());
        if (!ip.equals(request.getRemoteAddr()) || !ip.equals(request.getLocalAddr()) || !hostMatches
                || !originMatches) {
            reject(response, 403, write ? "WRITE_FORBIDDEN" : "LOCAL_ONLY", "需要可信本机请求");
            return;
        }
        if (write) {
            if (!enabled || !Collections.list(request.getHeaders("X-Radar-Scan")).equals(List.of("1"))) {
                reject(response, 403, "WRITE_FORBIDDEN", "本机写入未获准");
                return;
            }
            boolean jsonEdit = request.getRequestURI().equals(WebKnowledgeController.EDIT_PATH);
            if (jsonEdit) {
                // 该接口仅允许一个 JSON Content-Type。拒绝流式传输和压缩正文，预算以请求实际字节计。
                var types = Collections.list(request.getHeaders("Content-Type"));
                if (types.size()!=1 || !types.getFirst().matches("(?i)application/json(?:; *charset=(?:utf-8|\"utf-8\"))?")
                        || request.getHeader("Content-Encoding")!=null) {
                    reject(response, 415, "JSON_REQUIRED", "知识库编辑需要 UTF-8 JSON");
                    return;
                }
                long length=request.getContentLengthLong();
                if (request.getQueryString()!=null || request.getHeader("Transfer-Encoding")!=null || length<2) {
                    reject(response, 400, "INVALID_PARAMETER", "知识库正文需要明确长度且不得带查询参数");
                    return;
                }
                if (length>KnowledgeInput.MAX_BYTES) {
                    reject(response, 413, "BODY_TOO_LARGE", "知识库正文超过字节预算");
                    return;
                }
            } else if (request.getQueryString() != null || request.getContentLengthLong() > 0
                    || request.getHeader("Transfer-Encoding") != null
                    || (request.getContentLengthLong() < 0 && request.getInputStream().read() != -1)) {
                reject(response, 400, "INVALID_PARAMETER", "写入请求须无参数且正文为空");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    /** @param response 尚未提交的响应 @param status HTTP 状态 @param code 稳定代码 @param message 公开说明 */
    private void reject(HttpServletResponse response, int status, String code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        json.writeValue(response.getOutputStream(), new WebDto.Error(code, message));
    }
}
