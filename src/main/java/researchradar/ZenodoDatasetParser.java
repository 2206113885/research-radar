/*
 * 数据转换模块：为 ZenodoScanBatch 读取一页 Records JSON 的分页信号、候选身份和六字段数据集。
 */
package researchradar;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import researchradar.model.Dataset;

/** 封装平台 JSON 到领域对象的映射规则。解析只访问内存，调用者可在整页读取成功后再打开历史。 */
final class ZenodoDatasetParser {
    /** 只接受一个完整 JSON 文档。重复键会让字段含义不确定，尾随的另一个值也应作为整页错误。 */
    private final ObjectMapper mapper = new ObjectMapper().enable(
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS, DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);

    /** 平台给出的候选数量。缺失的总数仅能保证下界为零。
     * @param value 非负计数或下界
     * @param exact 是否为精确计数，只有精确值可以用作覆盖比例的分母 */
    record Total(long value, boolean exact) {}

    /**
     * 标识整页的成员。用排序后的只读副本比较两页，即使次序或已知 ID 的标题变了也能识别重放。
     * @param ids 本页所有可辨认的原始 ID，包括后来会因其他字段不合格而跳过的记录
     * @param unidentified 没有合法 ID 的元素以 JSON 文本参与重复页检查，与真正的 ID 分开存放
     */
    record PageMembers(List<String> ids, List<String> unidentified) {
        /** 仅排序识别重放的副本，业务记录和跳过诊断始终保留返回时的顺序。
         * @param ids 全部可辨认的 ID，重复出现也保留
         * @param unidentified 没有可辨认 ID 的原始元素 */
        PageMembers {
            ids = ids.stream().sorted().toList();
            unidentified = unidentified.stream().sorted().toList();
        }
    }

    /**
     * 一页同时携带分页依据和映射结果。有效记录保持原顺序，重复身份留给存储层判定。
     * @param datasets 通过类型、时间窗口与六字段校验的对象
     * @param skipped 每条被跳过记录在原数组中的位置及首个不符合的条件
     * @param members 用于核对不同候选 ID 数和整页重放
     * @param total 平台当前页提供的总数信息
     * @param nextPage 平台链接声明的页号，链接缺省时为空
     */
    record ParsedPage(List<Dataset> datasets, List<String> skipped, PageMembers members,
                      Total total, OptionalInt nextPage) {
        /** 保存列表快照，使调用方只能读取本次解析结果。
         * @param datasets 有效记录
         * @param skipped 跳过原因
         * @param members 原始候选成员
         * @param total 总数信息
         * @param nextPage 下一页号提示 */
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
     * @return 分页信号、有效记录与逐条诊断
     * @throws IOException JSON 不完整、整体结构或分页字段错误、服务端超出请求的页大小
     */
    ParsedPage parse(String body, ScanWindow window) throws IOException {
        Envelope page = readPage(body);
        JsonNode hits = page.hits();
        List<Dataset> datasets = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        List<String> unidentified = new ArrayList<>();
        for (int i = 0; i < hits.size(); i++) {
            JsonNode hit = hits.get(i);
            String id = recordId(hit.path("id"));
            if (id == null) {
                unidentified.add(hit.toString());
            } else {
                ids.add(id);
            }
            try {
                datasets.add(toDataset(hit, id, window));
            } catch (IllegalArgumentException invalidRecord) {
                // 记录级错误只影响当前元素。序号从 1 开始，即使 ID 缺失也能定位回原文。
                skipped.add("第 " + (i + 1) + " 条：" + invalidRecord.getMessage());
            }
        }
        return new ParsedPage(datasets, skipped, new PageMembers(ids, unidentified), page.total(), page.nextPage());
    }

    /** 两个 Zenodo 入口共享结构校验；分页保存还需要具体的下一页页号。
     * @param hits 原始记录数组
     * @param total 平台报告的计数证据
     * @param nextPage 若有链接，从链接核验得到的页号 */
    record Envelope(JsonNode hits, Total total, OptionalInt nextPage) {}

    /** @param body 整页原文
     * @return 已校验的数组与分页元数据
     * @throws IOException 畸形 JSON、无效计数或无效分页信号 */
    Envelope readPage(String body) throws IOException {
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
        if (hits.size() > ZenodoClient.SCAN_PAGE_SIZE) {
            throw new IOException("Zenodo 响应超出请求的页大小：" + hits.size());
        }

        Total total = readTotal(root.at("/hits/total"));
        if (total.exact() && total.value() < hits.size()) {
            throw new IOException("hits.total 小于当前页的记录数");
        }
        OptionalInt nextPage = readNextPage(root.path("links"));
        return new Envelope(hits, total, nextPage);
    }

    /**
     * Zenodo 匿名响应实测为整数。也区分搜索接口常见的 eq 精确值、gte 下界与缺省值。
     * @param node hits.total 字段，可能是缺失节点
     * @return 可用于分页判断的计数及其精度
     * @throws IOException 字段存在但类型、范围或关系无法解释
     */
    private static Total readTotal(JsonNode node) throws IOException {
        if (node.isMissingNode() || node.isNull()) {
            return new Total(0, false);
        }
        JsonNode value = node;
        boolean exact = true;
        if (node.isObject()) {
            value = node.path("value");
            exact = switch (node.path("relation").asText()) {
                case "eq" -> true;
                case "gte" -> false;
                default -> throw new IOException("hits.total.relation 需要 eq 或 gte");
            };
        }
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 0) {
            throw new IOException("hits.total 需要可表示的非负整数");
        }
        return new Total(value.longValue(), exact);
    }

    /**
     * 从绝对或相对链接的查询串读取唯一的正整数 page。只交回数字，调用方仍在原端点组装请求。
     * @param links 响应顶层 links，允许省略或没有 next
     * @return 下一页号或空值
     * @throws IOException 链接类型、URI 或页号不合法
     */
    private static OptionalInt readNextPage(JsonNode links) throws IOException {
        if (links.isMissingNode() || links.isNull()) {
            return OptionalInt.empty();
        }
        if (!links.isObject()) {
            throw new IOException("分页字段 links 需要对象");
        }
        JsonNode next = links.path("next");
        if (next.isMissingNode() || next.isNull()) {
            return OptionalInt.empty();
        }
        if (!next.isTextual()) {
            throw new IOException("分页字段 links.next 需要带页号的链接");
        }
        try {
            URI link = URI.create(next.textValue());
            if (link.getRawQuery() == null || (link.isAbsolute() && !isHttpAddress(link))) {
                throw new IOException("links.next 需要带查询参数的 HTTP(S) 或相对链接");
            }
            // 先按结构分隔，再分别解码。q 内编码的 &page= 只是普通查询文字。
            OptionalInt page = OptionalInt.empty();
            for (String parameter : link.getRawQuery().split("&")) {
                String[] pair = parameter.split("=", 2);
                if (!"page".equals(URLDecoder.decode(pair[0], StandardCharsets.UTF_8))) {
                    continue;
                }
                String number = pair.length == 2 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
                if (page.isPresent() || !number.matches("[1-9][0-9]*")) {
                    throw new IOException("links.next 需要唯一的正整数 page");
                }
                page = OptionalInt.of(Integer.parseInt(number));
            }
            if (page.isEmpty()) {
                throw new IOException("links.next 缺少 page");
            }
            return page;
        } catch (IllegalArgumentException invalid) {
            throw new IOException("links.next 的 URI 或 page 无效", invalid);
        }
    }

    /**
     * 提取顶层 ID、创建时间、页面链接及 metadata 中的字段，来源固定为 Zenodo。
     * @param hit 数组中的一个元素
     * @param id 按原文读取的业务 ID，无合法 ID 时为空引用
     * @param window 请求使用的时间范围
     * @return 一条可按现有格式保存的 Dataset
     * @throws IllegalArgumentException 元素类型、字段或创建时间不符合本次扫描要求
     */
    private static Dataset toDataset(JsonNode hit, String id, ScanWindow window) {
        checkedCreated(hit, id, window);
        String date = text(hit, "/metadata/publication_date");
        LocalDate publicationDate;
        try {
            // LocalDate 只表达完整日历日期。缺日、日期时间或不存在的闰日都无法无损映射。
            publicationDate = LocalDate.parse(date);
        } catch (DateTimeParseException invalid) {
            throw new IllegalArgumentException("/metadata/publication_date 需要有效的 ISO 完整日期", invalid);
        }
        return new Dataset(id, text(hit, "/metadata/title"), readDescription(hit),
                "Zenodo", publicationDate, pageLink(text(hit, "/links/self_html")));
    }

    /** 核对类型、平台 ID 和创建时间；两个入口共享相同的纳入窗口。
     * @param hit 当前元素
     * @param id 已读取的原始 ID
     * @param window 请求闭区间
     * @return 已核验的 UTC 创建时刻
     * @throws IllegalArgumentException 记录不满足共同要求 */
    static Instant checkedCreated(JsonNode hit, String id, ScanWindow window) {
        if (!hit.isObject()) {
            throw new IllegalArgumentException("记录必须是 JSON 对象");
        }
        if (!"dataset".equals(text(hit, "/metadata/resource_type/type"))) {
            throw new IllegalArgumentException("/metadata/resource_type/type 不是 dataset");
        }

        if (id == null) {
            throw new IllegalArgumentException("/id 需要正整数或非空字符串");
        }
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

        return timestamp;
    }

    /**
     * 读取可选描述。先区分 JSON 类型，字符串的空白判断由领域对象统一完成。
     * @param hit 当前候选记录
     * @return JSON 解码后的字符串原文，属性缺失或显式为 null 时返回 null
     * @throws IllegalArgumentException 属性有值但类型不是字符串
     */
    private static String readDescription(JsonNode hit) {
        JsonNode value = hit.at("/metadata/description");
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        // textValue 只读取文本节点。先检查类型，防止数字、布尔值或容器被当作缺失。
        if (!value.isTextual()) {
            throw new IllegalArgumentException("/metadata/description 需要字符串或 null");
        }
        return value.textValue();
    }

    /**
     * 将 JSON 正整数无损写成十进制字符串，平台若给出字符串 ID 则原样保留，包括前导零。
     * @param node 顶层 id 节点
     * @return 用于来源与 ID 联合身份的原文，缺失或类型不受支持时返回 null
     */
    static String recordId(JsonNode node) {
        if (node.isIntegralNumber() && node.bigIntegerValue().signum() > 0) {
            return node.asText();
        }
        if (node.isTextual() && !node.textValue().isBlank()) {
            return node.textValue();
        }
        return null;
    }

    /**
     * 读取必填文本。只检查类型和空白，保留 JSON 解码后的 Unicode、换行及 HTML 原文。
     * @param hit 当前记录对象
     * @param pointer 从记录根节点开始的字段路径
     * @return 字段原文
     * @throws IllegalArgumentException 缺失、null、空白或字段并非字符串
     */
    static String text(JsonNode hit, String pointer) {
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
    static URI pageLink(String value) {
        URI link;
        try {
            link = URI.create(value);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("/links/self_html 的 URI 格式无效", invalid);
        }
        if (!isHttpAddress(link)) {
            throw new IllegalArgumentException("/links/self_html 需要带主机名的 HTTP(S) 页面地址");
        }
        return link;
    }

    /** 检查绝对链接的协议和主机，供单条页面和分页链接复用。
     * @param link 已成功解析的 URI
     * @return 地址含主机且使用 HTTP 或 HTTPS 时为真 */
    private static boolean isHttpAddress(URI link) {
        return link.getHost() != null && ("https".equalsIgnoreCase(link.getScheme())
                || "http".equalsIgnoreCase(link.getScheme()));
    }
}
