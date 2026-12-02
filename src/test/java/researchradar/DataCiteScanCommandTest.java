/*
 * 命令集成测试：用独立 JVM 在临时工作目录分派 --scan-datacite，回环服务代替正式 API。
 */
package researchradar;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.DataCiteFixtures.*;
import static researchradar.ZenodoClientTest.reply;

/** 只替换时钟和网络地址，实际参数、词表选择、报告和相对历史路径均与用户运行命令时相同。 */
class DataCiteScanCommandTest {
    /** 子进程工作目录，里面的 config 与 data 与项目文件隔离。 */
    @TempDir
    Path directory;
    /** 当前用例的本机响应器。 */
    private HttpServer server;
    /** 统计传到 HTTP 服务的真实次数，包括任何错误的额外请求。 */
    private final AtomicInteger calls = new AtomicInteger();

    /** 子 JVM 的测试启动器，调用生产 Main 的命令分派，只注入固定时钟与本机地址。
     * @param args 本机端点与要分派的实际 CLI 参数 */
    public static void main(String[] args) {
        var client = new DataCiteClient(URI.create(args[0]), Duration.ofSeconds(4));
        System.exit(Main.run(new String[]{args[1]}, new ZenodoClient(), client, Clock.fixed(WINDOW.end(), ZoneOffset.UTC)));
    }

    /** 成功和失败的用例都释放回环端口。 */
    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** 同时观察所有字段、未命中的候选、计数分母、命中顺序与一份旧历史的原始字节。 */
    @Test
    void previewsMatchedAndUnmatchedRowsAndPreservesHistoryBytes() throws Exception {
        start(200, page());
        writeConfig("持续集成\ncode review\nCODE REVIEW\n未提供\n");
        Path history = directory.resolve("data/datasets.properties");
        Files.createDirectories(history.getParent());
        byte[] before = ("# 旧版六字段历史\r\ncount=1\r\ndataset.0.id=old\r\ndataset.0.title=旧记录\r\n"
                + "dataset.0.source=Zenodo\r\ndataset.0.description=\r\ndataset.0.publicationDate=2020-02-29\r\n"
                + "dataset.0.link=https://archive.example/old\r\n").getBytes(StandardCharsets.UTF_8);
        Files.write(history, before);
        String report = run(0);
        assertEquals(1, calls.get());
        assertArrayEquals(before, Files.readAllBytes(history));
        assertTrue(Files.notExists(history.resolveSibling("datasets.properties.lock")));
        assertTrue(report.contains("启用关键词（3 个）：持续集成、code review、未提供"));
        assertTrue(report.contains("平台候选总数（meta.total）：4"));
        assertTrue(report.contains("本页实际取得：4") && report.contains("本页有效 Dataset：3"));
        assertTrue(report.contains("本页跳过：1") && report.contains("第 3 条：attributes.types.resourceTypeGeneral"));
        var rows = report.split("(?m)^DOI：");
        assertEquals(4, rows.length);
        assertTrue(rows[1].startsWith("10.99999/RADAR.A") && rows[1].contains("标题：CODE REVIEW 样本"));
        assertTrue(rows[1].contains("描述：  持续集成实验  ") && rows[1].contains("命中关键词：持续集成、code review"));
        assertTrue(rows[1].contains("出版日期或年份：2020-03（dates[Issued]）"));
        assertTrue(rows[1].contains("DataCite 创建时间（UTC）：2026-12-02T00:00:00.123Z"));
        assertTrue(rows[1].contains("仓储账户：cern.zenodo") && rows[1].contains("页面链接：https://repository.example/datasets/a"));
        // 第二条的两个标题分别是 code 和 review。把它们拼成一句会伪造一个命中。
        assertTrue(rows[2].startsWith("10.99999/radar.b") && rows[2].contains("命中关键词：无"));
        assertTrue(rows[2].contains("描述：未提供") && rows[2].contains("出版日期或年份：未提供"));
        assertTrue(rows[3].startsWith("10.99999/radar.d") && rows[3].contains("命中关键词：code review"));
        assertTrue(report.contains("本页关键词命中记录数：2") && report.contains("本页有效但未命中：1"));
        assertTrue(report.contains("本页有效记录中可能属于 Zenodo：1"));
        assertTrue(report.contains("字段缺失条数（分母 3）") && report.contains("缺描述：2"));
        assertTrue(report.contains("缺出版日期或年份：1") && report.contains("缺仓储账户：1") && report.contains("缺页面链接：1"));
    }

    /** 满页并明确指向第二页时，只发送一个查询，已有损坏历史也不影响成功预览。 */
    @Test
    void stopsAfterOneFullPageDespiteNextAndUnreadableHistoryContent() throws Exception {
        var root = JSON.createObjectNode();
        var data = root.putArray("data");
        var template = first();
        for (int i = 1; i <= 25; i++) {
            String doi = "10.99999/fixture." + i;
            var item = template.deepCopy().put("id", doi);
            ((ObjectNode) item.get("attributes")).put("doi", doi);
            data.add(item);
        }
        root.putObject("meta").put("total", 26).put("page", 1).put("totalPages", 2);
        root.putObject("links").put("next", "?page%5Bnumber%5D=2&page%5Bsize%5D=25");
        start(200, root.toString());
        Path history = directory.resolve("data/datasets.properties");
        Files.createDirectories(history.getParent());
        byte[] invalid = {(byte) 0xff, 0x00};
        Files.write(history, invalid);
        String report = run(0);
        assertTrue(report.contains("内置资源") && report.contains("范围：仅第一页，最多 25 条"));
        assertTrue(report.contains("平台候选总数（meta.total）：26") && report.contains("本页实际取得：25"));
        assertTrue(report.contains("下一页链接（links.next）：已提供，本次未请求"));
        assertEquals(1, calls.get());
        assertArrayEquals(invalid, Files.readAllBytes(history));
        assertTrue(Files.notExists(history.resolveSibling("datasets.properties.lock")));
    }

    /** 空响应是可解释的成功。首次启动只读命令后仍没有 data 目录。 */
    @Test
    void emptyPreviewCreatesNoHistoryDirectory() throws Exception {
        start(200, "{\"data\":[],\"meta\":{\"total\":0}}");
        String report = run(0);
        assertTrue(report.contains("本页实际取得：0") && report.contains("本页关键词命中记录数：0"));
        assertEquals(1, calls.get());
        assertTrue(Files.notExists(directory.resolve("data")));
    }

    /** 即使 HTTP 状态为 200，JSON:API 错误对象也要从错误流报告，不能显示空结果。 */
    @Test
    void errorDocumentMakesTheCommandFail() throws Exception {
        start(200, "{\"errors\":[{\"title\":\"fixture error\"}]}");
        assertTrue(run(1).contains("DataCite 需要含 data 数组的成功响应"));
        assertEquals(1, calls.get());
        assertTrue(Files.notExists(directory.resolve("data")));
    }

    /** 空词表先于联网验证，且不会创建任何历史目录。 */
    @Test
    void invalidConfigurationPreventsTheRequest() throws Exception {
        start(500, "");
        writeConfig("# 本轮没有词\n\n");
        assertTrue(run(1).contains("关键词"));
        assertEquals(0, calls.get());
        assertTrue(Files.notExists(directory.resolve("data")));
    }

    /** @param status 回环服务的固定状态
     * @param body 每次请求都返回的正文，计数器用来暴露多余的请求
     * @throws IOException 监听失败 */
    private void start(int status, String body) throws IOException {
        server = serve(exchange -> {
            calls.incrementAndGet();
            reply(exchange, status, body);
        });
    }

    /** @param content 完整的临时 UTF-8 词表
     * @throws IOException 临时目录不可写 */
    private void writeConfig(String content) throws IOException {
        Path config = directory.resolve("config/keywords.txt");
        Files.createDirectories(config.getParent());
        Files.writeString(config, content, StandardCharsets.UTF_8);
    }

    /** 在临时目录启动 CLI 分派，分别核对退出码、成功流和错误流，收回意外挂起的子进程。
     * @param expectedCode 预期进程状态
     * @return 对应状态的输出内容，另一条流必须为空
     * @throws Exception 启动、等待或读取子进程输出失败 */
    private String run(int expectedCode) throws Exception {
        Path out = directory.resolve("stdout.txt");
        Path err = directory.resolve("stderr.txt");
        String classPath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classPath, DataCiteScanCommandTest.class.getName(), endpoint(server).toString(), "--scan-datacite")
                .directory(directory.toFile()).redirectOutput(out.toFile()).redirectError(err.toFile()).start();
        try {
            assertTrue(process.waitFor(12, TimeUnit.SECONDS), "子进程未及时结束");
            String output = Files.readString(out);
            String errors = Files.readString(err);
            assertEquals(expectedCode, process.exitValue(), errors + output);
            assertEquals("", expectedCode == 0 ? errors : output);
            return expectedCode == 0 ? output : errors;
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            }
        }
    }
}
