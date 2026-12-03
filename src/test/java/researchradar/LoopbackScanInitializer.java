/* 最终 Web 制品的测试装配：只用测试类路径提供两个回环客户端，生产 JAR 不包含本文件。 */
package researchradar;

import java.net.URI;
import java.nio.file.Path;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/** Boot 的测试启动器额外装入这一个类。保留原有数据解析、任务、事务和发布逻辑。 */
public final class LoopbackScanInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    /** @param context 尚未刷新、可登记扫描依赖的独立 Web 容器 */
    @Override public void initialize(ConfigurableApplicationContext context) {
        String base = "http://127.0.0.1:" + Integer.getInteger("radar.fixture.port");
        var timeout = MetadataHttpClient.REQUEST_TIMEOUT;
        var command = new SourcesScanCommand(new ZenodoSource(new ZenodoClient(URI.create(base + "/records"), timeout)),
                new DataCiteSource(new DataCiteClient(URI.create(base + "/dois"), timeout)), Path.of("config/keywords.txt"));
        // 等配置类解析出 Bean 定义后再提供实例，避免定义登记时清除过早放入的单例。
        context.addBeanFactoryPostProcessor(factory -> {
            // 仅测试启动器用 HTTP 客户端代替系统浏览器，与合成签发者完成一次真实回环跳转。
            var http=new PlanHttp();
            var session=new PlanSession(new PlanVault(Path.of("fixture-vault")),http,URI.create(base),uri ->
                    Thread.startVirtualThread(()->{
                        try(var browser=java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NORMAL).build()) {
                            browser.send(java.net.http.HttpRequest.newBuilder(uri).build(),java.net.http.HttpResponse.BodyHandlers.discarding());
                        } catch(Exception failure) { throw new IllegalStateException("模拟浏览器无法完成授权"); }
                    }));
            factory.registerSingleton("planHttp",http);
            factory.registerSingleton("planSession",session);
            factory.registerSingleton("planProvider",new ChatGptProvider(session,http,URI.create(base+"/v1/")));
            factory.registerSingleton("scanCommand", command);
            factory.registerSingleton("paperClock", java.time.Clock.fixed(java.time.Instant.parse("2026-12-02T00:00:00.123Z"),java.time.ZoneOffset.UTC));
            factory.registerSingleton("pdfCache",new PdfCache(Path.of("data/papers"),URI.create(base + "/pdf/"),
                    Path.of("arxiv.lock"),java.time.Duration.ofSeconds(15),PdfCache.MAX_BYTES));
            factory.registerSingleton("paperSource", new ArxivScan(URI.create(base + "/atom"),Path.of("arxiv.lock"),Path.of("paper-words")));
        });
    }
}
