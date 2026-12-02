/*
 * 扫描测试环境：两个集成测试类共用真实回环传输、临时 Properties 历史和命令输出捕获。
 */
package researchradar;

import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import researchradar.store.DatasetStore;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.ZenodoFixtures.WINDOW;

/** 封装测试环境的生命周期，由子类提供固定 HTTP 响应，双方共用同一条正式命令入口。 */
abstract class ZenodoScanTestSupport {
    /** JUnit 为每个用例创建并清理独立目录，连坏历史和写锁也只在此处产生。 */
    @TempDir
    Path directory;
    /** 临时目录中的真实历史路径，故意包含一级起初不存在的父目录。 */
    Path history;
    /** 与历史隔离的配置位置，防止开发者自己的词表干扰回归测试。 */
    Path keywordFile;
    /** 本例的回环服务器。连接失败用例会在请求前关闭监听。 */
    HttpServer server;
    /** 客户端沿用正式命令的传输逻辑，仅替换地址与等待时间。 */
    ZenodoClient client;
    /** 服务端线程按收到的顺序登记 URI，测试线程检查实际请求的页数与参数。 */
    final List<URI> requests = new CopyOnWriteArrayList<>();

    /** 保存一次命令实际产生的三个观测值，便于分别验证诊断和成功报告。
     * @param code 返回给 CLI 的状态码
     * @param out 标准输出
     * @param err 标准错误 */
    record Run(int code, String out, String err) {}

    /** 用给定的回环响应器启动服务。请求经过本机 TCP 连接，监听地址和历史均为本例专用。
     * @param handler 本例决定如何应答的服务端逻辑
     * @throws IOException 本地监听失败 */
    void startServer(HttpHandler handler) throws IOException {
        history = directory.resolve("data/datasets.properties");
        keywordFile = directory.resolve("config/keywords.txt");
        server = ZenodoClientTest.serve(exchange -> {
            requests.add(exchange.getRequestURI());
            handler.handle(exchange);
        });
        client = ZenodoClientTest.client(server, Duration.ofSeconds(5));
    }

    /** 写入本例自定义词表，真实命令将从该路径加载。
     * @param text 含换行的完整配置文本
     * @throws IOException 临时文件写入失败 */
    void writeKeywords(String text) throws IOException {
        Files.createDirectories(keywordFile.getParent());
        Files.writeString(keywordFile, text, StandardCharsets.UTF_8);
    }

    /** 不论断言是否通过都关闭仍在监听的测试服务器。 */
    @AfterEach
    void closeServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** 不借助产品代码创建含一条旧记录的有效历史，保留原字节以捕捉任何意外重写。
     * @return 写入的字节数组
     * @throws IOException 临时目录或文件不可写 */
    byte[] seedHistory() throws IOException {
        Files.createDirectories(history.getParent());
        byte[] bytes = """
                # 已有记录和固定换行让一次意外重写也可逐字节检出
                count=1
                dataset.0.id=old
                dataset.0.title=已有样本
                dataset.0.description=上一轮保存
                dataset.0.source=Zenodo
                dataset.0.publicationDate=2025-01-01
                dataset.0.link=https://zenodo.example/records/old
                """.getBytes(StandardCharsets.UTF_8);
        Files.write(history, bytes);
        return bytes;
    }

    /** 为每轮扫描重建存储实例，通过正式命令路径运行，同时捕获两个独立输出流。
     * @return 本轮真实返回码与输出 */
    Run scan() {
        var output = new ByteArrayOutputStream();
        var errors = new ByteArrayOutputStream();
        try (var out = new PrintStream(output, true, StandardCharsets.UTF_8);
             var err = new PrintStream(errors, true, StandardCharsets.UTF_8)) {
            int code = new ZenodoScanCommand(client, new DatasetStore(history), keywordFile).run(WINDOW, out, err);
            return new Run(code, output.toString(StandardCharsets.UTF_8), errors.toString(StandardCharsets.UTF_8));
        }
    }

    /** 逐行读出详情中的 ID，检查展示的具体对象和顺序。
     * @param run 一轮命令输出
     * @return 保留 ID 标签和首现顺序的行列表 */
    static List<String> detailIds(Run run) {
        return run.out().lines().filter(line -> line.startsWith("ID：")).toList();
    }

    /** 同时检查失败码、成功输出为空和预期错误原因，防止报告尚未保存的候选项。
     * @param run 待验证的失败调用
     * @param diagnosis 期望的失败阶段或原因 */
    static void assertFailure(Run run, String diagnosis) {
        assertEquals(1, run.code());
        assertEquals("", run.out());
        assertTrue(run.err().contains(diagnosis), run.err());
    }
}
