/* 最终制品验收：在独立数据库和工作目录启动 web JAR，像浏览器一样通过 TCP 查询。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.InetAddress;
import java.util.ArrayList;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.*;

/** 使用生产打包入口、真实 PostgreSQL 和固定元数据，继承逐例创建和清理的随机 schema。 */
abstract class WebJarTestServer extends PostgresTestSchema {
    /** HTTP 连接复用到该用例结束。 */
    final HttpClient client = HttpClient.newHttpClient();
    /** 全部外部 HTTP(S) 请求在测试 JVM 子进程中都经过该回环代理，供测试检测连接。 */
    private ServerSocket proxy;
    /** 测试拥有的后台服务。 */
    private Process process;
    /** 内嵌 Tomcat 实际绑定的动态端口。 */
    String base;

    /** 只传递本用例的数据库环境；监听 0 让操作系统直接分配空闲端口。 */
    void start() throws Exception {
        start(0);
    }

    /** @param fixturePort 零时使用 java -jar；正数时仅从测试目录装入固定回环来源的装配器 */
    void start(int fixturePort) throws Exception {
        start(fixturePort, fixturePort != 0);
    }

    /** @param fixturePort 零表示直接运行正式 JAR，正数启用固定回环响应
     * @param writes 是否显式开启扫描和恢复，可只验收恢复而完全不发出采集请求 */
    void start(int fixturePort, boolean writes) throws Exception {
        start(fixturePort,writes,false);
    }

    /** 将相对 JAR 路径交给父 JVM，保持运行目录与分析子进程目录不同。 */
    void start(int fixturePort, boolean writes, boolean relativeJar) throws Exception {
        proxy = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        var args = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin/java").toString(),
                "-Duser.home=" + directory, "-Dhttps.proxyHost=127.0.0.1", "-Dhttp.proxyHost=127.0.0.1",
                "-Dhttps.proxyPort=" + proxy.getLocalPort(), "-Dhttp.proxyPort=" + proxy.getLocalPort()));
        String jar = Path.of("target/research-radar-0.4.10.1-web.jar").toAbsolutePath().toString();
        if (relativeJar) jar=directory.toRealPath().relativize(Path.of(jar).toRealPath()).toString();
        if (fixturePort == 0) args.addAll(List.of("-jar", jar));
        else {
            var extra = directory.resolve("test-bootstrap");
            var target = extra.resolve("researchradar/LoopbackScanInitializer.class");
            Files.createDirectories(target.getParent());
            try (var input = LoopbackScanInitializer.class.getResourceAsStream("LoopbackScanInitializer.class")) {
                Files.copy(input, target);
            }
            var metadata = Files.createDirectory(extra.resolve("META-INF"));
            Files.writeString(metadata.resolve("spring.factories"),
                    "org.springframework.context.ApplicationContextInitializer=researchradar.LoopbackScanInitializer\n");
            args.addAll(List.of("-Dloader.path=" + extra, "-Dradar.fixture.port=" + fixturePort,
                    "-Dresearchradar.preview.windowEnd=" + DataCiteFixtures.WINDOW.end(),
                    "-cp", jar,
                    "org.springframework.boot.loader.launch.PropertiesLauncher"));
        }
        if (writes) args.add("--radar.web.scan-enabled=true");
        args.add("--server.port=0");
        var builder = new ProcessBuilder(args);
        var log = directory.resolve("server.log");
        builder.directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
        builder.environment().putAll(env);
        for (var source : ResourceSource.values()) builder.environment().remove(source.tokenVariable);
        builder.environment().remove(ProviderId.OPENAI.variable);
        builder.environment().remove(ProviderId.DEEPSEEK.variable);
        builder.environment().remove(ProviderId.VLLM.variable);
        // 即使开发机有真实服务，测试默认也只连接不可用的测试目标。
        for(String key:List.of("RADAR_OLLAMA_BASE_URL","RADAR_VLLM_BASE_URL"))
            builder.environment().put(key,fixturePort>0?env.getOrDefault("FIXTURE_"+key,"http://127.0.0.1:1/v1/"):"http://127.0.0.1:1/v1/");
        process = builder.start();
        var bound = Pattern.compile("Tomcat started on port (\\d+)");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (process.isAlive() && System.nanoTime() < deadline) {
            var port = bound.matcher(Files.readString(log));
            if (port.find()) {
                base = "http://127.0.0.1:" + port.group(1) + "/api/v1/";
                return;
            }
            Thread.sleep(50);
        }
        fail("最终 Web JAR 未在期限内监听\n" + Files.readString(log));
    }

    /** 终止并等待独立 JVM，检查采集客户端的默认 HTTP(S) 代理没有收到任何连接。 */
    @AfterEach void stopService() throws Exception {
        client.close();
        stopProcess();
    }

    /** 向本例独立 Web JVM 发送终止信号，核对无外部连接，再允许测试启动新实例。 */
    void stopProcess() throws Exception {
        if (process != null) {
            process.destroy();
            if (!process.waitFor(8, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                assertTrue(process.waitFor(5, TimeUnit.SECONDS));
                fail("Web 进程未能在期限内响应关闭");
            }
        }
        if (proxy != null) {
            try (var listener = proxy) {
                listener.setSoTimeout(100);
                assertThrows(SocketTimeoutException.class, () -> listener.accept().close(), "服务尝试了出站 HTTP");
            }
        }
        proxy = null;
        process = null;
    }

    /** @param path 相对资源地址 @param status 预期 HTTP 状态 @return 经过状态和媒体类型核对的 JSON */
    JsonNode get(String path, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(6)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("Content-Type").orElseThrow().startsWith("application/json"));
        // 输出只包含固定合成数据，保留可由 Failsafe XML 逐条复查的 HTTP 证据。
        System.out.println("HTTP " + status + " " + path + " " + response.body());
        return HistoryDatabase.JSON.readTree(response.body());
    }

}
