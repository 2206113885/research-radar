/* 最终 Web 制品的测试装配：只用测试类路径提供两个回环客户端，生产 JAR 不包含本文件。 */
package researchradar;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;

/** Boot 的测试启动器额外装入这一个类。保留原有数据解析、任务、事务和发布逻辑。 */
public final class LoopbackScanInitializer implements ApplicationContextInitializer<ConfigurableApplicationContext> {
    /** @param context 尚未刷新、可登记扫描依赖的独立 Web 容器 */
    @Override public void initialize(ConfigurableApplicationContext context) {
        String base = "http://127.0.0.1:" + Integer.getInteger("radar.fixture.port");
        var timeout = Duration.ofSeconds(20);
        var command = new SourcesScanCommand(new ZenodoSource(new ZenodoClient(URI.create(base + "/records"), timeout)),
                new DataCiteSource(new DataCiteClient(URI.create(base + "/dois"), timeout)), Path.of("config/keywords.txt"));
        // 等配置类解析出 Bean 定义后再提供实例，避免定义登记时清除过早放入的单例。
        context.addBeanFactoryPostProcessor(factory -> factory.registerSingleton("scanCommand", command));
    }
}
