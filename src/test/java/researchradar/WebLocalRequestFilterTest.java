/* 请求边界的单元回归：固定容器提供的连接属性，逐一变更对端、本端和浏览器头。 */
package researchradar;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

/** 用独立模拟请求观察过滤器是否把请求交给下一层，无需数据库或真正对外监听。 */
class WebLocalRequestFilterTest {
    /** @return 合法同源 GET 的容器属性 */
    private static MockHttpServletRequest request() {
        var request = new MockHttpServletRequest("GET", "/api/v1/config");
        request.setRemoteAddr("127.0.0.1");
        request.setLocalAddr("127.0.0.1");
        request.setLocalPort(8080);
        request.addHeader("Host", "127.0.0.1:8080");
        request.addHeader("Origin", "http://127.0.0.1:8080");
        return request;
    }

    /** @param request 待检请求，写开关保持默认关闭 @return HTTP 状态 */
    private static int status(MockHttpServletRequest request) throws Exception {
        var response = new MockHttpServletResponse();
        var chain = new MockFilterChain();
        new WebLocalRequestFilter(false, "127.0.0.1", "none", JsonMapper.builder().build())
                .doFilter(request, response, chain);
        assertEquals(response.getStatus() == 200, chain.getRequest() != null);
        return response.getStatus();
    }

    /** 使用文档保留地址模拟非回环 TCP 属性；头字段自称本机也不能替代容器属性。 */
    @Test void requiresBothLoopbackEndpoints() throws Exception {
        assertEquals(200, status(request()));
        var remote = request();
        remote.setRemoteAddr("192.0.2.2");
        remote.addHeader("X-Forwarded-For", "127.0.0.1");
        assertEquals(403, status(remote));
        var local = request();
        local.setLocalAddr("192.0.2.1");
        assertEquals(403, status(local));
    }

    /** 多个 Host 或 Origin 有歧义，读取同样被拒绝。 */
    @Test void requiresUnambiguousHeaders() throws Exception {
        var hosts = request();
        hosts.addHeader("Host", "other.invalid");
        assertEquals(403, status(hosts));
        var origins = request();
        origins.addHeader("Origin", "null");
        assertEquals(403, status(origins));
    }
}
