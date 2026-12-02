/*
 * Zenodo 测试数据模块：解析器和扫描集成测试共用固定的合成响应、UTC 时间及单字段变体。
 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/** 只为测试提供输入。测试在断言中独立写出窗口边界、应保存的记录和计数。 */
final class ZenodoFixtures {
    /** 固定截止时间，包含跨月份、精确到毫秒的起止边界。 */
    static final ZenodoScanWindow WINDOW = new ZenodoScanWindow(Instant.parse("2026-12-02T00:00:00.123Z"));
    /** 测试用树工具用于制作输入变体，生产解析器有自己的严格读取配置。 */
    static final ObjectMapper JSON = new ObjectMapper();

    /** 仅提供测试数据，无需创建实例。 */
    private ZenodoFixtures() {}

    /** 从测试类路径加载固定 JSON，工作目录可以是临时目录。
     * @return 含五种候选记录的 UTF-8 原文
     * @throws IOException 资源未打包或读取失败 */
    static String page() throws IOException {
        try (InputStream input = ZenodoFixtures.class.getResourceAsStream("/zenodo/recent-page.json")) {
            if (input == null) {
                throw new IOException("找不到测试响应 recent-page.json");
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 每次重新读取第一条，修改它不会污染其他用例。
     * @return 含六字段所需元数据的独立对象节点
     * @throws IOException 固定测试资源读取失败 */
    static ObjectNode first() throws IOException {
        return (ObjectNode) JSON.readTree(page()).at("/hits/hits/0");
    }

    /** 按给定顺序拼出一页，支持空列表和非对象元素。
     * @param records 要放入 hits.hits 的测试节点
     * @return 完整的 JSON 响应文本 */
    static String response(JsonNode... records) {
        ObjectNode root = JSON.createObjectNode();
        ArrayNode hits = root.putObject("hits").putArray("hits");
        for (JsonNode record : records) {
            hits.add(record);
        }
        return root.toString();
    }
}
