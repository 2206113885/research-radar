/*
 * DataCite 离线测试输入：解析器、客户端和命令测试共用固定的合成 JSON、UTC 窗口和随机本机端口。
 */
package researchradar;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/** 只负责制造可重复的测试输入。预期字段、计数与查询文本由各用例独立给出。 */
final class DataCiteFixtures {
    /** 固定毫秒边界，包含两个日历月份。 */
    static final ScanWindow WINDOW = new ScanWindow(Instant.parse("2026-12-02T00:00:00.123Z"));
    /** 制作独立的变体树，避免一个用例修改另一个用例的输入。 */
    static final ObjectMapper JSON = new ObjectMapper();

    /** 帮助方法都只依赖实参。 */
    private DataCiteFixtures() {}

    /** 从测试类路径读取完整首页，支持以临时目录为工作目录的子 JVM。
     * @return UTF-8 合成响应
     * @throws IOException 缺少 fixture 或读取失败 */
    static String page() throws IOException {
        try (var input = DataCiteFixtures.class.getResourceAsStream("/datacite/first-page.json")) {
            if (input == null) {
                throw new IOException("缺少 DataCite 合成首页");
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** @return 可独立修改的首条有效 DOI 资源
     * @throws IOException 固定响应不可读 */
    static ObjectNode first() throws IOException {
        return (ObjectNode) JSON.readTree(page()).at("/data/0");
    }

    /** 将一条变体装入合法的首页，可单独验证记录级错误。
     * @param record 测试准备的资源
     * @return meta.total 为 1 的完整响应 */
    static String single(ObjectNode record) {
        var root = JSON.createObjectNode();
        root.putArray("data").add(record);
        root.putObject("meta").put("total", 1);
        return root.toString();
    }

    /** 在 IPv4 回环地址上分配随机端口，以真实路径 /dois 接收测试查询。
     * @param handler 本例指定的响应逻辑
     * @return 需由用例在结束时关闭的服务器
     * @throws IOException 无法监听 */
    static HttpServer serve(HttpHandler handler) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/dois", handler);
        server.start();
        return server;
    }

    /** @param server 已绑定测试端口的服务器
     * @return 替代正式端点的本机地址 */
    static URI endpoint(HttpServer server) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/dois");
    }
}
