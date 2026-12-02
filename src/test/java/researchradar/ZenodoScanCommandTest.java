/*
 * 扫描集成测试：随机端口 HttpServer 经正式客户端、解析、筛选与存储一路运行到命令报告。
 * 每次调用使用独立的输出流，历史文件和锁只在 JUnit 分配的临时目录内读写。
 */
package researchradar;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import researchradar.model.Dataset;
import researchradar.store.DatasetStore;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.ZenodoFixtures.*;

/** 从请求地址、控制台详情和重新打开的磁盘历史三个位置独立观察同一批扫描。 */
class ZenodoScanCommandTest extends ZenodoScanTestSupport {
    /** 同一用例可在两次扫描之间更换服务器响应；volatile 使处理请求的线程能看到新值。 */
    private volatile String body;
    /** 服务端预设状态，配合坏正文核对先检查状态再解析的顺序。 */
    private volatile int status = 200;

    /** 建立正式命令可访问的回环端点，装入五条合成样例。
     * @throws IOException 测试资源或本地监听不可用 */
    @BeforeEach
    void openServer() throws IOException {
        body = page();
        startServer(exchange -> ZenodoClientTest.reply(exchange, status, body));
    }

    /** 核对线上查询的起止、排序、页大小及请求次数，再检查保存的详情和全部统计。
     * @throws IOException 读取保存的历史失败 */
    @Test
    void firstScanRequestsOnePageAndSavesOnlyLocalMatches() throws IOException {
        writeKeywords("software engineering\n");
        Run first = scan();
        assertEquals(0, first.code(), first.err());
        assertEquals("", first.err());
        assertEquals(1, requests.size(), "末页按平台总数和缺省的下一页链接确认，只应请求一次");
        URI uri = requests.getFirst();
        assertEquals("/api/records", uri.getPath());
        assertEquals("q=(\"software engineering\") AND created:[2026-11-25T00:00:00.123Z TO 2026-12-02T00:00:00.123Z]"
                + "&type=dataset&size=25&sort=mostrecent&page=1", uri.getQuery());
        List<String> lines = first.out().lines().toList();
        assertTrue(lines.containsAll(List.of("第 1 页：HTTP 200，5 条",
                "记录创建时间（UTC，含两端）：2026-11-25T00:00:00.123Z 至 2026-12-02T00:00:00.123Z",
                "实际获取记录数：5", "有效数据集数：4", "有效数据集中缺少描述的记录数：1", "跳过数量：1",
                "筛选命中数：3", "筛选命中且缺少描述的记录数：1", "筛选排除数：1",
                "新增数量：3", "重复数量：0", "保存后的历史总数：3", "  第 1 页第 4 条：/metadata/resource_type/type 不是 dataset",
                "描述：未提供")), first.out());
        assertEquals(List.of("ID：101", "ID：002", "ID：105"), detailIds(first));
        List<Dataset> saved = new DatasetStore(history).load().getDatasets();
        assertEquals(List.of("101", "002", "105"), saved.stream().map(Dataset::getId).toList());
        assertEquals("<p>中文 &amp; 转义</p>\n路径 C:\\data", saved.getFirst().getDescription());
        assertEquals("", saved.getLast().getDescription());
        assertTrue(first.out().contains("数据集链接：https://zenodo.example/records/002"));
    }

    /** 从回环端点收到的原始参数入手，只解码一次，核对引号、尾随反斜杠、结构符和 UTF-8 文本。
     * @throws IOException 临时词表写入失败 */
    @Test
    void sendsSpecialCharactersInsideQuotedPhrasesAndEncodesQOnce() throws IOException {
        writeKeywords("C++ & 代码 #1 (v2): \"审查\" \\path/100%?\nx\") OR *:* OR (\"y\\\n");
        Run run = scan();
        assertEquals(0, run.code(), run.err());
        assertEquals(1, requests.size());
        URI uri = requests.getFirst();
        assertNull(uri.getRawFragment());
        // 先按原始 & 拆开再解码；若关键词中的 & 被当成参数分隔符，参数数量会变化。
        String[] parameters = uri.getRawQuery().split("&");
        assertEquals(5, parameters.length);
        assertEquals(List.of("type=dataset", "size=25", "sort=mostrecent", "page=1"),
                List.of(parameters[1], parameters[2], parameters[3], parameters[4]));
        assertTrue(parameters[0].contains("%2B%2B%20%26%20%E4%BB%A3%E7%A0%81%20%231"));
        assertTrue(parameters[0].contains("%5C%22"));
        assertTrue(parameters[0].contains("%5C%5Cpath%2F100%25%3F"));
        String expected = "q=(\"C++ & 代码 #1 (v2): \\\"审查\\\" \\\\path/100%?\" OR \"x\\\") OR *:* OR (\\\"y\\\\\")"
                + " AND created:[2026-11-25T00:00:00.123Z TO 2026-12-02T00:00:00.123Z]";
        assertEquals(expected, URLDecoder.decode(parameters[0], StandardCharsets.UTF_8));
    }

    /** 六次出现包括无效项、排除项、历史项及同 ID 的两个标题，独立重算每个词的 ID 集合。
     * @throws IOException 准备已有历史、固定响应或重新读取磁盘失败 */
    @Test
    void countsDistinctValidIdsPerKeywordAndExplainsOnlyTheSavedContent() throws IOException {
        writeKeywords("Technical Debt\nself-admitted technical debt\nCode Review\n无命中\ntechnical debt");
        seedHistory(); // old 的本次命中可参加逐词统计，但不能列为新发现。
        ObjectNode firstNew = entry("new", "SELF-ADMITTED TECHNICAL DEBT");
        ((ObjectNode) firstNew.path("metadata")).put("description", "technical debt 再次出现");
        ObjectNode old = entry("old", "Code Review");
        ObjectNode later = entry("new", "Technical Debt + Code Review");
        ObjectNode review = entry("review", "复核材料");
        ((ObjectNode) review.path("metadata")).put("description", "code review 与 CODE REVIEW");
        ObjectNode invalid = entry("invalid", "Technical Debt");
        ((ObjectNode) invalid.path("metadata")).putArray("description").add("Technical Debt");
        body = response(firstNew, old, later, review, entry("other", "平台匹配"), invalid);

        Run run = scan();
        assertEquals(0, run.code(), run.err());
        List<String> lines = run.out().lines().toList();
        assertTrue(lines.containsAll(List.of("关键词配置来源：自定义文件 " + keywordFile,
                "启用关键词（4 个）：Technical Debt、self-admitted technical debt、Code Review、无命中",
                "实际获取记录数：6", "可辨认的不同候选 ID 数：5", "有效数据集数：5", "跳过数量：1",
                "筛选命中数：4", "筛选排除数：1", "筛选命中的不同候选 ID 数：3",
                "新增数量：2", "重复数量：2", "保存后的历史总数：3")), run.out());
        assertEquals(List.of("  Technical Debt：1", "  self-admitted technical debt：1", "  Code Review：3", "  无命中：0"),
                lines.subList(lines.indexOf("  Technical Debt：1"), lines.indexOf("  无命中：0") + 1));
        assertEquals(List.of("ID：new", "ID：review"), detailIds(run));
        assertEquals(List.of("命中关键词：Technical Debt、self-admitted technical debt", "命中关键词：Code Review"),
                lines.stream().filter(line -> line.startsWith("命中关键词：")).toList());
        List<Dataset> disk = new DatasetStore(history).load().getDatasets();
        assertEquals(List.of("old", "new", "review"), disk.stream().map(Dataset::getId).toList());
        assertEquals("SELF-ADMITTED TECHNICAL DEBT", disk.get(1).getTitle());
    }

    /** 空文件和只有注释的文件都属于已配置，失败必须早于第一个 GET 和存储加锁。
     * @param text 两种没有有效词的文件内容
     * @throws IOException 准备临时文件或读取历史失败 */
    @ParameterizedTest
    @EmptySource
    @ValueSource(strings = {"\uFEFF # 注释\r\n \t\n　"})
    void emptyOverrideStopsBeforeNetworkAndHistory(String text) throws IOException {
        writeKeywords(text);
        assertConfigFailure("没有有效关键词");
    }

    /** 目录、无效 UTF-8 和悬空链接都是实际读取问题，不可因内置资源可用而继续查询。
     * @param kind 覆盖路径上的错误类型
     * @throws IOException 准备临时文件或读取历史失败 */
    @ParameterizedTest
    @ValueSource(strings = {"目录", "错误编码", "悬空链接"})
    void unreadableOverrideStopsBeforeNetworkAndHistory(String kind) throws IOException {
        Files.createDirectories(keywordFile.getParent());
        switch (kind) {
            case "目录" -> Files.createDirectory(keywordFile);
            case "错误编码" -> Files.write(keywordFile, new byte[]{'a', '\n', (byte) 0xC3, 0x28});
            default -> Files.createSymbolicLink(keywordFile, keywordFile.resolveSibling("missing"));
        }
        assertConfigFailure("关键词配置读取失败");
    }

    /** 固定旧历史的原始字节，同时观测两条输出流、本机服务器和锁文件。
     * @param diagnosis 预期的配置诊断
     * @throws IOException 准备或检查历史失败 */
    private void assertConfigFailure(String diagnosis) throws IOException {
        byte[] original = seedHistory();
        Run run = scan();
        assertFailure(run, diagnosis);
        assertTrue(run.err().contains(keywordFile.toString()), run.err());
        assertTrue(requests.isEmpty());
        assertArrayEquals(original, Files.readAllBytes(history));
        assertFalse(Files.exists(history.resolveSibling("datasets.properties.lock")));
    }

    /** 第二次从同一磁盘历史开始，命中项全部重复，报告中没有旧详情。
     * @throws IOException 历史重新打开失败 */
    @Test
    void replayReportsZeroNewRecords() throws IOException {
        assertEquals(0, scan().code());
        Run again = scan();
        assertEquals(0, again.code(), again.err());
        assertTrue(again.out().lines().toList().containsAll(List.of(
                "筛选命中数：3", "有效数据集中缺少描述的记录数：1", "筛选命中且缺少描述的记录数：1",
                "新增数量：0", "重复数量：3", "保存后的历史总数：3", "本次没有新发现。")));
        assertEquals(List.of(), detailIds(again));
        assertEquals(3, new DatasetStore(history).load().size());
    }

    /** 无描述的有效输入还包括排除项和重复项，计数应早于落盘去重。两次同身份的标题可命中不同词。
     * @throws IOException 准备临时词表、固定响应或读取保存结果失败 */
    @Test
    void countsMissingDescriptionsBeforeFilteringAndDeduplication() throws IOException {
        writeKeywords("Review\nCI\n未提供");
        ObjectNode hit = entry("same", "CI checks");
        ObjectNode other = entry("other", "日志");
        ObjectNode repeated = entry("same", "review notes");
        for (ObjectNode record : List.of(hit, other, repeated)) {
            ((ObjectNode) record.path("metadata")).remove("description");
        }
        body = response(hit, other, repeated);
        Run run = scan();
        assertEquals(0, run.code(), run.err());
        List<String> lines = run.out().lines().toList();
        assertTrue(lines.containsAll(List.of("实际获取记录数：3", "有效数据集数：3", "有效数据集中缺少描述的记录数：3",
                "跳过数量：0", "筛选命中数：2", "筛选命中且缺少描述的记录数：2", "筛选排除数：1",
                "筛选命中的不同候选 ID 数：1", "  Review：1", "  CI：1", "  未提供：0",
                "新增数量：1", "重复数量：1", "保存后的历史总数：1", "描述：未提供")), run.out());
        assertEquals(List.of("ID：same"), detailIds(run));
        assertEquals(List.of("命中关键词：CI"), lines.stream().filter(line -> line.startsWith("命中关键词：")).toList());
        Dataset saved = new DatasetStore(history).load().getDatasets().getFirst();
        assertEquals("CI checks", saved.getTitle());
        assertEquals("", saved.getDescription());
    }

    /** 历史身份、同批重复和两条新身份交错出现，保存与报告都应保留首次内容及顺序。
     * @throws IOException 准备样本或读取历史失败 */
    @Test
    void mixedBatchReportsExactlyTheNewlySavedRecords() throws IOException {
        assertEquals(0, scan().code());
        ObjectNode old = entry("101", "software engineering 改后的旧标题");
        ObjectNode a = entry("203", "新条目 A · software engineering");
        ObjectNode b = entry("201", "新条目 B · software engineering");
        ObjectNode repeated = entry("203", "software engineering 同批后来的标题");
        body = response(old, a, b, repeated);
        Run mixed = scan();
        assertEquals(0, mixed.code(), mixed.err());
        assertTrue(mixed.out().lines().toList().containsAll(List.of(
                "筛选命中数：4", "新增数量：2", "重复数量：2", "保存后的历史总数：5",
                "标题：新条目 A · software engineering", "标题：新条目 B · software engineering")));
        assertEquals(List.of("ID：203", "ID：201"), detailIds(mixed));
        assertFalse(mixed.out().contains("改后的旧标题"));
        assertFalse(mixed.out().contains("同批后来的标题"));
        List<Dataset> saved = new DatasetStore(history).load().getDatasets();
        assertEquals(List.of("101", "002", "105", "203", "201"), saved.stream().map(Dataset::getId).toList());
        assertEquals("Software Engineering \"回归\" 🧪", saved.getFirst().getTitle());
        assertEquals("新条目 A · software engineering", saved.get(3).getTitle());
    }

    /** 空页是一次成功的零发现扫描，首次保存生成可再次打开的空历史。
     * @throws IOException 读取保存结果失败 */
    @Test
    void emptyPageIsASuccessfulScan() throws IOException {
        body = "{\"hits\":{\"total\":0,\"hits\":[]}}";
        Run empty = scan();
        assertEquals(0, empty.code(), empty.err());
        assertTrue(empty.out().lines().toList().containsAll(List.of("实际获取记录数：0", "有效数据集数：0",
                "有效数据集中缺少描述的记录数：0", "跳过数量：0", "筛选命中数：0", "筛选命中且缺少描述的记录数：0",
                "新增数量：0", "重复数量：0", "保存后的历史总数：0",
                "实际请求页数：1", "平台报告的候选总数：0", "分页结束原因：空页，分页结束",
                "是否存在尚未获取的候选记录：否（按本次平台响应）", "平台候选覆盖比例：不适用（平台候选为 0）")));
        assertEquals(1, requests.size());
        assertTrue(Files.isRegularFile(history));
        assertEquals(0, new DatasetStore(history).load().size());
    }

    /** 原数组含有候选却无可映射记录时，每条均须有原因，报告能与真正的空页区分。
     * @throws IOException 准备对照样本或读取历史失败 */
    @Test
    void allSkippedRecordsAreVisibleInTheReport() throws IOException {
        assertEquals(0, scan().code());
        body = response(JSON.nullNode(), first().putNull("created"));
        Run result = scan();
        assertEquals(0, result.code(), result.err());
        assertTrue(result.out().lines().toList().containsAll(List.of("实际获取记录数：2", "有效数据集数：0",
                "跳过数量：2", "  第 1 页第 1 条：记录必须是 JSON 对象", "  第 1 页第 2 条：/created 需要非空字符串",
                "有效数据集中缺少描述的记录数：0", "筛选命中数：0", "新增数量：0", "重复数量：0", "保存后的历史总数：3")));
        assertTrue(detailIds(result).isEmpty());
        assertEquals(3, new DatasetStore(history).load().size());
    }

    /** 格式错误、缺失数组、尾随第二个文档，在已有历史和新目录中都不能写入。
     * @param invalid 无法作为完整响应使用的正文
     * @throws IOException 准备与检查文件失败 */
    @ParameterizedTest
    @ValueSource(strings = {"{\"hits\":{\"hits\":[", "{\"error\":\"unexpected shape\"}", "{\"hits\":{\"hits\":[]}} {}"})
    void parseFailureNeverTouchesHistory(String invalid) throws IOException {
        body = invalid;
        assertFailure(scan(), "响应");
        assertFalse(Files.exists(history.getParent()), "失败不能建立历史或锁文件");
        byte[] original = seedHistory();
        assertFailure(scan(), "响应");
        assertArrayEquals(original, Files.readAllBytes(history));
    }

    /** 用限流或故障状态搭配非法 JSON，确认诊断来自 HTTP，原历史逐字节相同。
     * @param httpStatus 服务端返回的非 2xx 状态
     * @throws IOException 准备与检查历史失败 */
    @ParameterizedTest
    @ValueSource(ints = {429, 503})
    void statusFailurePrecedesParsingAndSaving(int httpStatus) throws IOException {
        byte[] original = seedHistory();
        status = httpStatus;
        body = "这一页不是 JSON";
        assertFailure(scan(), "HTTP " + httpStatus);
        assertArrayEquals(original, Files.readAllBytes(history));
    }

    /** 在真实请求前关闭监听端口，连接失败后历史及成功输出都受到保护。
     * @throws IOException 准备或读取历史失败 */
    @Test
    void connectionFailurePreservesHistory() throws IOException {
        byte[] original = seedHistory();
        server.stop(0);
        server = null;
        assertFailure(scan(), "网络请求失败");
        assertArrayEquals(original, Files.readAllBytes(history));
    }

    /** 即使整页有可保存的命中，也必须先成功恢复历史。
     * @throws IOException 准备损坏样本或读取历史失败 */
    @Test
    void corruptHistoryStopsTheReport() throws IOException {
        Files.createDirectories(history.getParent());
        byte[] damaged = "count=1\ndataset.0.id=旧记录\n".getBytes(StandardCharsets.UTF_8);
        Files.write(history, damaged);
        assertFailure(scan(), "历史文件格式错误");
        assertArrayEquals(damaged, Files.readAllBytes(history));
    }

    /** JSON 转义能携带单个高代理项，UTF-8 Writer 会在发布前拒绝它。验证真实写入失败的报告边界。
     * @throws IOException 准备或检查原始文件失败 */
    @Test
    void failedWritePreservesBytesAndWithholdsReport() throws IOException {
        byte[] original = seedHistory();
        body = page().replace("Software Engineering", "Software Engineering\\uD800");
        assertFailure(scan(), "扫描失败");
        assertArrayEquals(original, Files.readAllBytes(history));
        assertTrue(Files.isRegularFile(history.resolveSibling("datasets.properties.lock")),
                "本例必须已进入存储阶段，不能因提前解析失败而通过");
        try (var files = Files.list(history.getParent())) {
            assertFalse(files.anyMatch(path -> path.toString().endsWith(".tmp")));
        }
    }

    /** 持有真实文件锁时禁止发布已经解析出的命中，释放后用同一页立即重试。
     * @throws IOException 测试历史、锁或读写失败 */
    @Test
    void lockedStoreReportsNoDiscoveriesAndCanRetry() throws IOException {
        byte[] original = seedHistory();
        Path lock = history.resolveSibling("datasets.properties.lock");
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock held = channel.lock()) {
            assertTrue(held.isValid());
            assertFailure(scan(), "正在保存");
            assertArrayEquals(original, Files.readAllBytes(history));
        }
        Run retry = scan();
        assertEquals(0, retry.code(), retry.err());
        assertEquals(List.of("ID：101", "ID：002", "ID：105"), detailIds(retry));
    }

    /** 修改单条合成输入的身份、标题和对应页面，保留其余有效字段。
     * @param id 新字符串 ID
     * @param title 新标题
     * @return 可放入模拟响应的独立节点
     * @throws IOException 读取固定样本失败 */
    private static ObjectNode entry(String id, String title) throws IOException {
        ObjectNode hit = first().put("id", id);
        ((ObjectNode) hit.path("metadata")).put("title", title);
        ((ObjectNode) hit.path("links")).put("self_html", "https://zenodo.example/records/" + id);
        return hit;
    }
}
