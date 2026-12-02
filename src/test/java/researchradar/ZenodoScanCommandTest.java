/*
 * 扫描集成测试：随机端口 HttpServer 经正式客户端、解析、筛选与存储一路运行到命令报告。
 * 每次调用使用独立的输出流，历史文件和锁只在 JUnit 分配的临时目录内读写。
 */
package researchradar;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import researchradar.model.Dataset;
import researchradar.store.DatasetStore;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.ZenodoFixtures.*;

/** 从请求地址、控制台详情和重新打开的磁盘历史三个位置独立观察同一批扫描。 */
class ZenodoScanCommandTest {
    /** JUnit 为每个用例创建并清理独立目录，连坏历史和写锁也只在此处产生。 */
    @TempDir
    Path directory;
    /** 临时目录中的真实历史路径，故意包含一级起初不存在的父目录。 */
    private Path history;
    /** 本例的回环服务器。连接失败用例会在请求前关闭监听。 */
    private HttpServer server;
    /** 客户端沿用正式命令的传输逻辑，仅替换地址与等待时间。 */
    private ZenodoClient client;
    /** 同一用例可在两次扫描之间更换服务器响应；volatile 使处理请求的线程能看到新值。 */
    private volatile String body;
    /** 服务端预设状态，配合坏正文核对先检查状态再解析的顺序。 */
    private volatile int status = 200;
    /** 服务端线程按收到的顺序登记 URI，测试线程检查实际请求的页数与参数。 */
    private final List<URI> requests = new CopyOnWriteArrayList<>();

    /** 保存一次命令实际产生的三个观测值，便于分别验证诊断和成功报告。
     * @param code 返回给 CLI 的状态码
     * @param out 标准输出
     * @param err 标准错误 */
    private record Run(int code, String out, String err) {}

    /** 建立正式命令可访问的回环端点，装入五条合成样例。
     * @throws IOException 测试资源或本地监听不可用 */
    @BeforeEach
    void openServer() throws IOException {
        history = directory.resolve("data/datasets.properties");
        body = page();
        server = ZenodoClientTest.serve(exchange -> {
            requests.add(exchange.getRequestURI());
            ZenodoClientTest.reply(exchange, status, body);
        });
        client = ZenodoClientTest.client(server, Duration.ofSeconds(5));
    }

    /** 不论断言是否通过都关闭仍在监听的测试服务器。 */
    @AfterEach
    void closeServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** 核对线上查询的起止、排序、页大小及请求次数，再检查保存的详情和全部统计。
     * @throws IOException 读取保存的历史失败 */
    @Test
    void firstScanRequestsOnePageAndSavesOnlyLocalMatches() throws IOException {
        Run first = scan();
        assertEquals(0, first.code(), first.err());
        assertEquals("", first.err());
        assertEquals(1, requests.size(), "响应含下一页链接也只应请求一次");
        URI uri = requests.getFirst();
        assertEquals("/api/records", uri.getPath());
        assertEquals("q=\"software engineering\" AND created:[2026-11-25T00:00:00.123Z TO 2026-12-02T00:00:00.123Z]"
                + "&type=dataset&size=5&sort=mostrecent&page=1", uri.getQuery());
        List<String> lines = first.out().lines().toList();
        assertTrue(lines.containsAll(List.of("HTTP 200",
                "记录创建时间（UTC，含两端）：2026-11-25T00:00:00.123Z 至 2026-12-02T00:00:00.123Z",
                "原始记录数：5", "有效数据集数：3", "跳过数量：2", "筛选命中数：2", "筛选排除数：1",
                "新增数量：2", "重复数量：0", "保存后的历史总数：2", "  第 4 条：/metadata/resource_type/type 不是 dataset",
                "  第 5 条：/metadata/description 需要非空字符串")), first.out());
        assertEquals(List.of("ID：101", "ID：002"), detailIds(first));
        List<Dataset> saved = new DatasetStore(history).load().getDatasets();
        assertEquals(List.of("101", "002"), saved.stream().map(Dataset::getId).toList());
        assertEquals("<p>中文 &amp; 转义</p>\n路径 C:\\data", saved.getFirst().getDescription());
        assertTrue(first.out().contains("数据集链接：https://zenodo.example/records/002"));
    }

    /** 第二次从同一磁盘历史开始，命中项全部重复，报告中没有旧详情。
     * @throws IOException 历史重新打开失败 */
    @Test
    void replayReportsZeroNewRecords() throws IOException {
        assertEquals(0, scan().code());
        Run again = scan();
        assertEquals(0, again.code(), again.err());
        assertTrue(again.out().lines().toList().containsAll(List.of(
                "筛选命中数：2", "新增数量：0", "重复数量：2", "保存后的历史总数：2", "本次没有新发现。")));
        assertEquals(List.of(), detailIds(again));
        assertEquals(2, new DatasetStore(history).load().size());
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
                "筛选命中数：4", "新增数量：2", "重复数量：2", "保存后的历史总数：4",
                "标题：新条目 A · software engineering", "标题：新条目 B · software engineering")));
        assertEquals(List.of("ID：203", "ID：201"), detailIds(mixed));
        assertFalse(mixed.out().contains("改后的旧标题"));
        assertFalse(mixed.out().contains("同批后来的标题"));
        List<Dataset> saved = new DatasetStore(history).load().getDatasets();
        assertEquals(List.of("101", "002", "203", "201"), saved.stream().map(Dataset::getId).toList());
        assertEquals("Software Engineering \"回归\" 🧪", saved.getFirst().getTitle());
        assertEquals("新条目 A · software engineering", saved.get(2).getTitle());
    }

    /** 空页是一次成功的零发现扫描，首次保存生成可再次打开的空历史。
     * @throws IOException 读取保存结果失败 */
    @Test
    void emptyPageIsASuccessfulScan() throws IOException {
        body = "{\"hits\":{\"hits\":[]}}";
        Run empty = scan();
        assertEquals(0, empty.code(), empty.err());
        assertTrue(empty.out().lines().toList().containsAll(List.of("原始记录数：0", "有效数据集数：0",
                "跳过数量：0", "筛选命中数：0", "新增数量：0", "重复数量：0", "保存后的历史总数：0")));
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
        assertTrue(result.out().lines().toList().containsAll(List.of("原始记录数：2", "有效数据集数：0",
                "跳过数量：2", "  第 1 条：记录必须是 JSON 对象", "  第 2 条：/created 需要非空字符串",
                "筛选命中数：0", "新增数量：0", "重复数量：0", "保存后的历史总数：2")));
        assertTrue(detailIds(result).isEmpty());
        assertEquals(2, new DatasetStore(history).load().size());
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
        assertEquals(List.of("ID：101", "ID：002"), detailIds(retry));
    }

    /** 不借助产品代码创建旧格式的有效空历史，保留原字节以捕捉任何意外重写。
     * @return 写入的字节数组
     * @throws IOException 临时目录或文件不可写 */
    private byte[] seedHistory() throws IOException {
        Files.createDirectories(history.getParent());
        byte[] bytes = "# 旧格式历史\ncount=0\n".getBytes(StandardCharsets.UTF_8);
        Files.write(history, bytes);
        return bytes;
    }

    /** 为每轮扫描重建存储实例，通过正式命令路径运行，同时捕获两个独立输出流。
     * @return 本轮真实返回码与输出 */
    private Run scan() {
        var output = new ByteArrayOutputStream();
        var errors = new ByteArrayOutputStream();
        try (var out = new PrintStream(output, true, StandardCharsets.UTF_8);
             var err = new PrintStream(errors, true, StandardCharsets.UTF_8)) {
            int code = new ZenodoScanCommand(client, new DatasetStore(history)).run(WINDOW, out, err);
            return new Run(code, output.toString(StandardCharsets.UTF_8), errors.toString(StandardCharsets.UTF_8));
        }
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

    /** 逐行读出详情中的 ID，检查展示的具体对象和顺序。
     * @param run 一轮命令输出
     * @return 保留 ID 标签和首现顺序的行列表 */
    private static List<String> detailIds(Run run) {
        return run.out().lines().filter(line -> line.startsWith("ID：")).toList();
    }

    /** 同时检查失败码、成功输出为空和预期错误原因，防止报告尚未保存的候选项。
     * @param run 待验证的失败调用
     * @param diagnosis 期望的失败阶段或原因 */
    private static void assertFailure(Run run, String diagnosis) {
        assertEquals(1, run.code());
        assertEquals("", run.out());
        assertTrue(run.err().contains(diagnosis), run.err());
    }
}
