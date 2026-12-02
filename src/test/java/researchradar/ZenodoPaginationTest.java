/*
 * 分页集成测试：按所请求的页号从回环服务发回固定响应，观察请求、报告与历史文件。
 */
package researchradar;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import researchradar.model.Dataset;
import researchradar.store.DatasetStore;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.ZenodoFixtures.*;

/** 在正式扫描入口观测有界分页、跨页保存和失败时的文件状态，所有服务器与历史均在本机。 */
class ZenodoPaginationTest extends ZenodoScanTestSupport {
    /** 由测试线程登记响应，服务端线程按实际页号读取。 */
    private final Map<Integer, HttpHandler> pages = new ConcurrentHashMap<>();

    /** 启动本机随机端口的 Records 端点。给未安排的页返回 404，能捕捉一次额外请求。
     * @throws IOException 本地监听失败 */
    @BeforeEach
    void openServer() throws IOException {
        startServer(exchange -> {
            HttpHandler reply = pages.get(requestedPage(exchange.getRequestURI()));
            if (reply == null) {
                ZenodoClientTest.reply(exchange, 404, "未安排的测试页");
            } else {
                reply.handle(exchange);
            }
        });
    }

    /** 两整页加三条尾页，逐页核对同一窗口、可信端点、全批统计及实际落盘的六字段详情。
     * @throws IOException 构造响应或读取历史失败 */
    @Test
    void collectsThreePagesInOneWindowAndReportsExactlyWhatReachedDisk() throws IOException {
        writeKeywords("software engineering\ncode review\n");
        // 即便链接提供别的主机名、路径及业务参数，唯一可采信的提示仍是下一页号。
        String other = "http://localhost:" + server.getAddress().getPort() + "/unused?size=1&type=other&page=2";
        servePage(1, numberedPage(300, 25, 53, other));
        var second = numberedPage(325, 25, 53, "?page=3");
        ((ObjectNode) second.at("/hits/hits/9/metadata")).put("description", 7);
        ((ObjectNode) second.at("/hits/hits/10/metadata")).remove("description");
        servePage(2, second);
        var third = numberedPage(350, 3, 53, null);
        ((ObjectNode) third.at("/hits/hits/1/metadata")).put("title", "仅平台索引匹配");
        servePage(3, third);

        Run result = scan();
        assertReport(result, "实际请求页数：3", "第 1 页：HTTP 200，25 条", "第 2 页：HTTP 200，25 条",
                "第 3 页：HTTP 200，3 条", "实际获取记录数：53", "平台报告的候选总数：53",
                "是否达到页数上限：否", "是否存在尚未获取的候选记录：否（按本次平台响应）",
                "分页结束原因：不足一页且无后续信号", "平台候选覆盖比例：53/53（100.0%）",
                "有效数据集数：52", "有效数据集中缺少描述的记录数：1", "筛选命中且缺少描述的记录数：1",
                "跳过数量：1", "  第 2 页第 10 条：/metadata/description 需要字符串或 null",
                "筛选命中数：51", "筛选排除数：1", "新增数量：51", "重复数量：0", "保存后的历史总数：51");
        assertEquals(3, requests.size());
        for (int i = 0; i < requests.size(); i++) {
            assertEquals("/api/records", requests.get(i).getPath());
            assertEquals("q=(\"software engineering\" OR \"code review\") AND created:[2026-11-25T00:00:00.123Z TO "
                    + "2026-12-02T00:00:00.123Z]&type=dataset&size=25&sort=mostrecent&page=" + (i + 1),
                    requests.get(i).getQuery());
        }
        List<Dataset> disk = new DatasetStore(history).load().getDatasets();
        List<String> expected = IntStream.rangeClosed(300, 352).filter(id -> id != 334 && id != 351)
                .mapToObj(Integer::toString).toList();
        assertEquals(expected, disk.stream().map(Dataset::getId).toList());
        assertEquals(expected.stream().map(id -> "ID：" + id).toList(), detailIds(result));
        // 从磁盘恢复六字段，再逐条补上样例已知的唯一命中词，核对整段详情和顺序。
        String details = String.join(System.lineSeparator(), disk.stream()
                .map(dataset -> Main.formatDataset(dataset) + System.lineSeparator() + "命中关键词：software engineering")
                .toList());
        assertTrue(result.out().endsWith("本次新发现：" + System.lineSeparator() + details + System.lineSeparator()));
    }

    /** 服务端在第一页到来时改写磁盘词表。核对本轮两个请求、筛选和报告都使用启动快照，
     * 再次启动才采用后来保存的词表。
     * @throws IOException 准备临时配置和两个固定响应失败 */
    @Test
    void changingTheFileDuringPaginationOnlyAffectsTheNextScan() throws IOException {
        writeKeywords("coding agent\nGitHub Actions");
        var firstPage = numberedPage(1, 1, 2, "?page=2");
        ((ObjectNode) firstPage.at("/hits/hits/0/metadata")).put("title", "coding agent traces");
        var secondPage = numberedPage(2, 1, 2, null);
        ((ObjectNode) secondPage.at("/hits/hits/0/metadata")).put("description", "Logs from GITHUB ACTIONS");
        pages.put(1, exchange -> {
            writeKeywords("replacement");
            ZenodoClientTest.reply(exchange, 200, firstPage.toString());
        });
        servePage(2, secondPage);

        Run original = scan();
        assertReport(original, "启用关键词（2 个）：coding agent、GitHub Actions", "筛选命中数：2", "新增数量：2",
                "  coding agent：1", "  GitHub Actions：1", "命中关键词：coding agent", "命中关键词：GitHub Actions");
        String query = "q=(\"coding agent\" OR \"GitHub Actions\") AND created:[2026-11-25T00:00:00.123Z TO "
                + "2026-12-02T00:00:00.123Z]&type=dataset&size=25&sort=mostrecent&page=";
        assertEquals(List.of(query + 1, query + 2), requests.stream().map(URI::getQuery).toList());

        requests.clear();
        servePage(1, numberedPage(3, 1, 1, null));
        assertReport(scan(), "启用关键词（1 个）：replacement", "  replacement：0", "筛选命中数：0",
                "本次没有新发现。", "保存后的历史总数：2");
        assertEquals(1, requests.size());
        assertTrue(requests.getFirst().getQuery().startsWith("q=(\"replacement\") AND created:["));
    }

    /** 先建立旧历史，再让第二页重现第一页的末条。两类重复都计数，首次内容和顺序保留。
     * @throws IOException 读写临时历史或构造响应失败 */
    @Test
    void distinguishesSeenCandidatesFromNewDiscoveries() throws IOException {
        servePage(1, (ObjectNode) JSON.readTree(page()));
        assertEquals(0, scan().code()); // 固定页先保存 101、002 和仅凭标题命中的 105。
        requests.clear();
        servePage(1, numberedPage(101, 25, 28, "?page=2"));
        var second = numberedPage(125, 3, 28, null);
        ((ObjectNode) second.at("/hits/hits/0/metadata")).put("title", "software engineering 跨页变更");
        servePage(2, second);
        Run result = scan();
        assertReport(result, "实际获取记录数：28", "筛选命中数：28", "新增数量：25", "重复数量：3",
                "保存后的历史总数：28", "可辨认的不同候选 ID 数：27", "平台候选覆盖比例：27/28（96.4%）",
                "是否存在尚未获取的候选记录：是（按平台总数与已见候选比较）");
        List<Dataset> disk = new DatasetStore(history).load().getDatasets();
        assertEquals("Software Engineering \"回归\" 🧪", disk.getFirst().getTitle());
        assertEquals("002", disk.get(1).getId());
        assertEquals("105", disk.get(2).getId());
        assertEquals("", disk.get(2).getDescription(), "已有的空描述也须保留首次内容");
        assertEquals("software engineering 样本 125", disk.get(25).getTitle());
        List<String> added = IntStream.rangeClosed(102, 127).filter(id -> id != 105).mapToObj(Integer::toString).toList();
        assertEquals(added, disk.subList(3, disk.size()).stream().map(Dataset::getId).toList());
        assertEquals(added.stream().map(id -> "ID：" + id).toList(), detailIds(result));
    }

    /** 第十页可能恰好结束，也可能明确还有第十一页。两者都只能发十次请求。
     * @param total 服务端的固定候选总数
     * @throws IOException 构造测试页或读取历史失败 */
    @ParameterizedTest
    @ValueSource(ints = {250, 251})
    void separatesReachingTheBudgetFromTruncation(int total) throws IOException {
        for (int n = 1; n <= 10; n++) {
            String next = n * 25 < total ? "?page=" + (n + 1) : null;
            servePage(n, numberedPage((n - 1) * 25 + 1, 25, total, next));
        }
        Run result = scan();
        assertReport(result, "平台报告的候选总数：" + total, "实际请求页数：10", "实际获取记录数：250",
                "是否达到页数上限：是", "新增数量：250");
        if (total == 251) {
            assertReport(result, "分页状态：有限覆盖（请求预算截断）", "分页结束原因：有限覆盖，已用完页数预算，平台仍指示有候选",
                    "是否存在尚未获取的候选记录：是（平台仍有后续信号）", "平台候选覆盖比例：250/251（99.6%）");
        } else {
            assertReport(result, "分页状态：完整分页（按返回信号自然结束）", "分页结束原因：已达到平台报告总数且无下一页链接",
                    "是否存在尚未获取的候选记录：否（按本次平台响应）");
        }
        assertEquals(IntStream.rangeClosed(1, 10).boxed().toList(),
                requests.stream().map(ZenodoPaginationTest::requestedPage).toList());
        assertEquals(250, new DatasetStore(history).load().size());
    }

    /** 缺省 next 时仍可按总数构造下一页；总数也缺省时，满页用一次预算探测空末页。
     * @param withTotal 是否有精确的平台总数
     * @throws IOException 构造本地响应失败 */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void advancesSafelyWhenTheNextLinkIsMissing(boolean withTotal) throws IOException {
        Integer total = withTotal ? 26 : null;
        servePage(1, numberedPage(1, 25, total, null));
        servePage(2, numberedPage(26, withTotal ? 1 : 0, total, null));
        Run result = scan();
        assertReport(result, "实际请求页数：2", "实际获取记录数：" + (withTotal ? 26 : 25));
        assertEquals(2, requests.size());
        if (withTotal) {
            assertReport(result, "平台候选覆盖比例：26/26（100.0%）");
        } else {
            assertReport(result, "平台报告的候选总数：未知", "分页结束原因：空页，分页结束",
                    "是否存在尚未获取的候选记录：未知（现有分页证据不足）");
        }
    }

    /** 没有精确总数和链接的十个满页只能说明可能还有候选，不能把预算用尽解读为末页。
     * @throws IOException 构造本地响应失败 */
    @Test
    void reportsUnknownRemainderAtProbeBudget() throws IOException {
        for (int n = 1; n <= 10; n++) {
            servePage(n, numberedPage(n * 25, 25, null, null));
        }
        Run result = scan();
        assertReport(result, "实际请求页数：10", "新增数量：250", "是否达到页数上限：是",
                "分页结束原因：有限覆盖，已用完页数预算，仍需探测下一页",
                "是否存在尚未获取的候选记录：未知（现有分页证据不足）");
        assertEquals(10, requests.size());
    }

    /** 第三页重放第一页，改变顺序和标题并继续声称还有下一页，整批均不得发布。
     * @throws IOException 构造响应或读取原字节失败 */
    @Test
    void detectsNonAdjacentReplayedMembers() throws IOException {
        byte[] original = seedHistory();
        servePage(1, numberedPage(1, 25, 100, "?page=2"));
        servePage(2, numberedPage(26, 25, 100, "?page=3"));
        var replay = numberedPage(1, 25, 100, "?page=4");
        ((ObjectNode) replay.at("/hits/hits/0/metadata")).put("title", "变动后的标题");
        ArrayNode hits = (ArrayNode) replay.at("/hits/hits");
        hits.add(hits.remove(0));
        servePage(3, replay);
        assertUnpublished(scan(), original, 3, "重复页面");
    }

    /** 回指、跳页、重复参数、缺页号和非 HTTP 链接均在当前页拒绝。
     * @param next 服务端返回的异常链接文字
     * @throws IOException 构造响应或读取原字节失败 */
    @ParameterizedTest
    @ValueSource(strings = {"?page=1", "?page=3", "?page=2&%70age=2", "?q=x%26page%3D2",
            "?page=-2", "ftp://localhost/file?page=2", "bad uri"})
    void rejectsInvalidContinuation(String next) throws IOException {
        byte[] original = seedHistory();
        servePage(1, numberedPage(1, 25, 55, next));
        assertUnpublished(scan(), original, 1, "links.next");
    }

    /** 第一页可保存，第二页分别限流、返回坏 JSON 或提前关闭正文，原文件及锁均不应受影响。
     * @param fault 后页的固定失败方式
     * @throws IOException 构造响应或读取原字节失败 */
    @ParameterizedTest
    @ValueSource(strings = {"HTTP", "JSON", "截断传输"})
    void laterPageFailureNeverPublishes(String fault) throws IOException {
        byte[] original = seedHistory();
        servePage(1, numberedPage(1, 25, 32, "?page=2"));
        String diagnosis;
        switch (fault) {
            case "HTTP" -> {
                pages.put(2, exchange -> ZenodoClientTest.reply(exchange, 429, "rate limited"));
                diagnosis = "HTTP 429";
            }
            case "JSON" -> {
                pages.put(2, exchange -> ZenodoClientTest.reply(exchange, 200, "{\"hits\":"));
                diagnosis = "JSON 无效";
            }
            default -> {
                pages.put(2, exchange -> {
                    // 声明 100 字节却只发送一个字节就关闭连接，客户端无法收齐正文。
                    try (exchange) {
                        exchange.sendResponseHeaders(200, 100);
                        exchange.getResponseBody().write('x');
                    }
                });
                diagnosis = "网络请求失败";
            }
        }
        assertUnpublished(scan(), original, 2, diagnosis);
    }

    /** 空页仍有 next，或服务端仍报告尚有记录，两种矛盾都必须在触碰存储前发现。
     * @param withLink 空页是否携带显式链接
     * @throws IOException 构造响应或读取原字节失败 */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectsContradictoryEmptyPage(boolean withLink) throws IOException {
        byte[] original = seedHistory();
        servePage(1, numberedPage(1, 0, withLink ? 0 : 19, withLink ? "?page=2" : null));
        assertUnpublished(scan(), original, 1, "空页");
    }

    /** 独立页面的总数发生变化时继续读取有效页，报告展示观测值并保留未知覆盖。
     * @throws IOException 构造两页响应失败 */
    @Test
    void reportsChangingTotalsWithoutInventingCoverage() throws IOException {
        servePage(1, numberedPage(1, 25, 27, "?page=2"));
        servePage(2, numberedPage(26, 1, 26, null));
        Run result = scan();
        assertReport(result, "实际获取记录数：26", "新增数量：26",
                "平台报告的候选总数：无法核实（各页精确值 [27, 26] 与本次观测无法确定统一分母）",
                "平台候选覆盖比例：无法核实（缺少统一精确总数或候选 ID）");
    }

    /** 服务器可以在一张短页上明确继续；gte 即使数值等于所取条数也只能报告下界。
     * @throws IOException 构造固定响应失败 */
    @Test
    void followsAnExplicitNextOnAShortPageAndKeepsLowerBound() throws IOException {
        var firstPage = numberedPage(1, 2, null, "?page=2");
        ((ObjectNode) firstPage.path("hits")).putObject("total").put("relation", "gte").put("value", 2);
        servePage(1, firstPage);
        servePage(2, numberedPage(3, 1, null, null));
        assertReport(scan(), "实际请求页数：2", "实际获取记录数：3", "新增数量：3",
                "平台报告的候选总数：至少 2（下界）", "是否存在尚未获取的候选记录：未知（现有分页证据不足）",
                "平台候选覆盖比例：无法核实（缺少统一精确总数或候选 ID）");
    }

    /** 元素缺少 ID 时仍进入原始数及跳过统计，但无法核实不同身份的覆盖比例。
     * @throws IOException 构造固定响应失败 */
    @Test
    void accountsForUnidentifiableCandidatesBeforeFiltering() throws IOException {
        var page = numberedPage(1, 2, 2, null);
        ((ObjectNode) page.at("/hits/hits/1")).remove("id");
        servePage(1, page);
        assertReport(scan(), "平台报告的候选总数：2", "实际获取记录数：2", "可辨认的不同候选 ID 数：1",
                "有效数据集数：1", "跳过数量：1", "  第 1 页第 2 条：/id 需要正整数或非空字符串",
                "平台候选覆盖比例：无法核实（缺少统一精确总数或候选 ID）");
    }

    /** 注册不可变的响应文本，确保跨线程的服务器按 URI 页号返回事先准备好的内容。
     * @param number 请求页号
     * @param page 待序列化的固定响应 */
    private void servePage(int number, ObjectNode page) {
        String json = page.toString();
        pages.put(number, exchange -> ZenodoClientTest.reply(exchange, 200, json));
    }

    /** @param uri 本机服务器观察到的请求 URI
     * @return 查询中实际发送的页号，缺失时返回 0 使服务端返回 404 */
    private static int requestedPage(URI uri) {
        for (String parameter : uri.getRawQuery().split("&")) {
            if (parameter.startsWith("page=")) {
                return Integer.parseInt(parameter.substring("page=".length()));
            }
        }
        return 0;
    }

    /** @param run 命令实际结果
     * @param lines 必须逐行完整出现的统计和结束理由 */
    private static void assertReport(Run run, String... lines) {
        assertEquals(0, run.code(), run.err());
        assertEquals("", run.err());
        assertTrue(run.out().lines().toList().containsAll(List.of(lines)), run.out());
    }

    /** 核对失败页号、请求次数、空成功输出，以及原字节和锁文件。锁从未出现可排除逐页保存。
     * @param result 扫描命令返回值和输出
     * @param original 原先历史的字节
     * @param page 预期失败页号，也是本例的请求总数
     * @param diagnosis 异常原因的一部分
     * @throws IOException 历史读取失败 */
    private void assertUnpublished(Run result, byte[] original, int page, String diagnosis) throws IOException {
        assertFailure(result, diagnosis);
        assertTrue(result.err().contains("第 " + page + " 页："), result.err());
        assertEquals(page, requests.size());
        assertArrayEquals(original, Files.readAllBytes(history));
        assertFalse(Files.exists(history.resolveSibling("datasets.properties.lock")));
    }
}
