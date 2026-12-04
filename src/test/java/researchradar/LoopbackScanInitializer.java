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
            var http=fixtureHttp(URI.create(base));
            var session=new PlanSession(new PlanVault(Path.of("fixture-vault")),http,URI.create(base),uri ->
                    Thread.startVirtualThread(()->{
                        try(var browser=java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NORMAL).build()) {
                            browser.send(java.net.http.HttpRequest.newBuilder(uri).build(),java.net.http.HttpResponse.BodyHandlers.discarding());
                        } catch(Exception failure) { throw new IllegalStateException("模拟浏览器无法完成授权"); }
                    }));
            factory.registerSingleton("planHttp",http);
            factory.registerSingleton("planSession",session);
            var member=new ChatGptProvider(session,http);
            factory.registerSingleton("planProvider",member);
            factory.registerSingleton("providers",new ProviderRegistry(member,
                    new ApiKeyProvider(ProviderId.OPENAI,"fixture-openai",http),
                    new ApiKeyProvider(ProviderId.DEEPSEEK,"fixture-deepseek",http),
                    new LocalProvider(ProviderId.OLLAMA,System.getenv("RADAR_OLLAMA_BASE_URL"),null,http),
                    new LocalProvider(ProviderId.VLLM,System.getenv("RADAR_VLLM_BASE_URL"),"fixture-local",http)));
            var scanners = new java.util.EnumMap<ResourceSource,ResourceScanner>(ResourceSource.class);
            for (var source : ResourceSource.values()) scanners.put(source,new ResourceScanner(source,
                    URI.create(base + source.endpoint.getPath()),null,Path.of("resource-words"),java.time.Duration.ZERO));
            factory.registerSingleton("resourceSources",new WebResourceController.ResourceSources(scanners));
            factory.registerSingleton("scanCommand", command);
            factory.registerSingleton("paperClock", java.time.Clock.fixed(java.time.Instant.parse("2026-12-02T00:00:00.123Z"),java.time.ZoneOffset.UTC));
            factory.registerSingleton("pdfCache",new PdfCache(Path.of("data/papers"),URI.create(base + "/pdf/"),
                    Path.of("arxiv.lock"),java.time.Duration.ofSeconds(15),PdfCache.MAX_BYTES));
            factory.registerSingleton("paperSource", new ArxivScan(URI.create(base + "/atom"),Path.of("arxiv.lock"),Path.of("paper-words")));
        });
    }
    /** 仅测试类路径可将固定官方请求交给合成服务。未知 URI 立即失败，不会尝试真实网络。 */
    static PlanHttp fixtureHttp(URI loopback) {
        return new PlanHttp((provider,call)->{
            URI uri=call.uri();
            if(uri.getScheme().equals("http") && uri.getHost().equals("127.0.0.1") && uri.getPort()==loopback.getPort()) return call;
            String operation=uri.getPath().substring(uri.getPath().lastIndexOf('/')+1);
            if(!uri.equals(provider.endpoint(operation))) throw new IllegalArgumentException("服务商与固定端点不符");
            String path=provider==ProviderId.CHATGPT?"/v1/":"/"+provider.name().toLowerCase(java.util.Locale.ROOT)+"/";
            return java.net.http.HttpRequest.newBuilder(call,(name,value)->true).uri(loopback.resolve(path+operation)).build();
        });
    }
}
