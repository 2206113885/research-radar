/*
 * 数据转换模块：读取 Zenodo 的一页 JSON，为扫描命令提供六字段 Dataset 和逐条跳过原因。
 */
package researchradar;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import researchradar.model.Dataset;

/** 封装平台 JSON 到领域对象的映射规则。解析只访问内存，调用者可在整页读取成功后再打开历史。 */
final class ZenodoDatasetParser {
    /** 只接受一个完整 JSON 文档。重复键会让字段含义不确定，尾随的另一个值也应作为整页错误。 */
    private final ObjectMapper mapper = new ObjectMapper().enable(
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    /**
     * 两份只读列表共同说明原始数组每个元素的去向。有效记录保持原顺序，重复身份留给存储层判定。
     * @param datasets 通过类型、时间窗口与六字段校验的对象
     * @param skipped 每条被跳过记录在原数组中的位置及首个不符合的条件
     */
    record ParsedPage(List<Dataset> datasets, List<String> skipped) {
        /** 保存列表快照，使调用方只能读取本次解析结果。
         * @param datasets 有效记录
         * @param skipped 跳过原因 */
        ParsedPage {
            datasets = List.copyOf(datasets);
            skipped = List.copyOf(skipped);
        }

        /** @return 本页数组长度，每个元素恰好属于有效或跳过中的一种 */
        int rawCount() {
            return datasets.size() + skipped.size();
        }
    }

    /**
     * 先读取完整 JSON 树并验证 hits.hits 数组，再分别处理每个元素。空数组是有效的一页。
     * @param body 已成功获取的响应正文
     * @param window 请求使用的同一创建时间窗口
     * @return 本页的有效记录与逐条诊断
     * @throws IOException JSON 不完整、整体结构错误或服务端超出请求的页大小
     */
    ParsedPage parse(String body, ZenodoScanWindow window) throws IOException {
        JsonNode root;
        try {
            root = mapper.readTree(body);
        } catch (JsonProcessingException invalid) {
            throw new IOException("Zenodo 响应 JSON 无效：" + invalid.getOriginalMessage(), invalid);
        }
        // at 使用 JSON Pointer 逐层定位。直接检查数组类型，避免把缺字段的错误页当成零命中。
        JsonNode hits = root == null ? null : root.at("/hits/hits");
        if (hits == null || !hits.isArray()) {
            throw new IOException("Zenodo 响应缺少合法的 hits.hits 数组");
        }
        if (hits.size() > ZenodoClient.PAGE_SIZE) {
            throw new IOException("Zenodo 响应超出请求的页大小：" + hits.size());
        }

        List<Dataset> datasets = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (int i = 0; i < hits.size(); i++) {
            try {
                datasets.add(toDataset(hits.get(i), window));
            } catch (IllegalArgumentException invalidRecord) {
                // 记录级错误只影响当前元素。序号从 1 开始，即使 ID 缺失也能定位回原文。
                skipped.add("第 " + (i + 1) + " 条：" + invalidRecord.getMessage());
            }
        }
        return new ParsedPage(datasets, skipped);
    }

    /**
     * 提取顶层 ID、创建时间、页面链接及 metadata 中的字段，来源固定为 Zenodo。
     * @param hit 数组中的一个元素
     * @param window 请求使用的时间范围
     * @return 一条可按现有格式保存的 Dataset
     * @throws IllegalArgumentException 元素类型、字段或创建时间不符合本次扫描要求
     */
    private static Dataset toDataset(JsonNode hit, ZenodoScanWindow window) {
        if (!hit.isObject()) {
            throw new IllegalArgumentException("记录必须是 JSON 对象");
        }
        if (!"dataset".equals(text(hit, "/metadata/resource_type/type"))) {
            throw new IllegalArgumentException("/metadata/resource_type/type 不是 dataset");
        }

        String id = recordId(hit.path("id"));
        String created = text(hit, "/created");
        Instant timestamp;
        try {
            // 真实响应含微秒和 +00:00。其他明确的偏移量也能换算成同一条 UTC 时间轴。
            timestamp = OffsetDateTime.parse(created).toInstant();
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException("/created 需要带时区偏移的 ISO 日期时间", invalid);
        }
        if (!window.contains(timestamp)) {
            throw new IllegalArgumentException("/created 位于本次 UTC 窗口之外");
        }

        String date = text(hit, "/metadata/publication_date");
        LocalDate publicationDate;
        try {
            // LocalDate 只表达完整日历日期。缺日、日期时间或不存在的闰日都无法无损映射。
            publicationDate = LocalDate.parse(date);
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException("/metadata/publication_date 需要有效的 ISO 完整日期", invalid);
        }
        return new Dataset(id, text(hit, "/metadata/title"), text(hit, "/metadata/description"),
                "Zenodo", publicationDate, pageLink(text(hit, "/links/self_html")));
    }

    /**
     * 将 JSON 正整数无损写成十进制字符串，平台若给出字符串 ID 则原样保留，包括前导零。
     * @param node 顶层 id 节点
     * @return 用于来源与 ID 联合身份的原文
     * @throws IllegalArgumentException ID 缺失、空白或类型不受支持
     */
    private static String recordId(JsonNode node) {
        if (node.isIntegralNumber() && node.bigIntegerValue().signum() > 0) {
            return node.asText();
        }
        if (node.isTextual() && !node.textValue().isBlank()) {
            return node.textValue();
        }
        throw new IllegalArgumentException("/id 需要正整数或非空字符串");
    }

    /**
     * 读取必填文本。只检查类型和空白，保留 JSON 解码后的 Unicode、换行及 HTML 原文。
     * @param hit 当前记录对象
     * @param pointer 从记录根节点开始的字段路径
     * @return 字段原文
     * @throws IllegalArgumentException 缺失、null、空白或字段并非字符串
     */
    private static String text(JsonNode hit, String pointer) {
        JsonNode value = hit.at(pointer);
        if (!value.isTextual() || value.textValue().isBlank()) {
            throw new IllegalArgumentException(pointer + " 需要非空字符串");
        }
        return value.textValue();
    }

    /**
     * 检查 self_html 给出的可访问页面地址。只解析 URI 的结构，不请求该页面。
     * @param value 响应明确提供的链接
     * @return 带主机名的绝对 HTTP 或 HTTPS 地址
     * @throws IllegalArgumentException 链接格式、协议或主机无效
     */
    private static URI pageLink(String value) {
        URI link;
        try {
            link = URI.create(value);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("/links/self_html 的 URI 格式无效", invalid);
        }
        if (link.getHost() == null || !("https".equalsIgnoreCase(link.getScheme())
                || "http".equalsIgnoreCase(link.getScheme()))) {
            throw new IllegalArgumentException("/links/self_html 需要带主机名的 HTTP(S) 页面地址");
        }
        return link;
    }
}
