/* Web 入口：为本机 API 建立独立的 Spring 容器，与 CLI 的 Main 分别打包启动。 */
package researchradar;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** 自动配置提供 MVC、Tomcat 和 Jackson 3。显式导入查询和受控扫描业务类，便于核对服务能执行哪些操作。 */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
@Import({WebKnowledgeController.class, WebResearchController.class, WebDataAnalysisController.class, WebRelationController.class, WebResourceController.class, WebController.class, WebService.class, WebErrors.class, WebScanController.class, WebScanConsoleController.class,
        WebPaperController.class, WebFullTextController.class, WebAnalysisController.class, WebLocalRequestFilter.class, WebConfigController.class, WebReportController.class, WebWorkbench.class})
public class WebApplication {
    /** 本进程固定的运行产物目录；扫描与恢复共享，HTTP 参数无法改写。 */
    static final Path DATA = Path.of("data");

    /** @param args Spring 启动参数，例如 --server.port=8081 */
    public static void main(String[] args) {
        var app = new SpringApplication(WebApplication.class);
        app.setHeadless(false);
        app.run(args);
    }

    /** 我的科研只依赖同一数据库配置。 */
    @Bean KnowledgeStore knowledgeStore() { return new KnowledgeStore(databaseEnvironment()); }

    /** 数据库仓库只接收 JDBC 相关环境变量。API Key 专由各适配器读取。 */
    private static Map<String,String> databaseEnvironment() {
        return System.getenv().entrySet().stream().filter(entry -> entry.getKey().startsWith("RADAR_DB_"))
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey,Map.Entry::getValue));
    }

    /** @return 读取既有 RADAR_DB 环境变量的仓库；首次请求才打开 JDBC 连接 */
    @Bean
    WebRepository repository() {
        return new WebRepository(databaseEnvironment());
    }

    /** 关联操作沿用同一进程时钟和 JDBC 配置。 */
    @Bean RelationStore relationStore(Clock clock) { return new RelationStore(databaseEnvironment(),clock); }
    @Bean RelationLookup relationLookup(Clock clock) { return new RelationLookup(clock); }

    /** 数据分析使用单独的私有目录和固定平台适配器，复用数据库连接参数与时钟。 */
    @Bean DataAnalysisStore dataAnalysisStore() { return new DataAnalysisStore(databaseEnvironment()); }
    @Bean DataFiles dataFiles() { return new DataFiles(Path.of("private","datasets")); }
    @Bean DataPlatforms dataPlatforms(Clock clock) { return new DataPlatforms(clock); }

    /** 资源扫描与查询分别绑定各自的凭据和数据库环境。 */
    @Bean ResourceStore resourceStore() { return new ResourceStore(databaseEnvironment()); }
    @Bean WebResourceController.ResourceSources resourceSources() {
        var sources = new java.util.EnumMap<ResourceSource,ResourceScanner>(ResourceSource.class);
        for (var source : ResourceSource.values()) sources.put(source,new ResourceScanner(source));
        return new WebResourceController.ResourceSources(sources);
    }

    /** 论文与数据集分别持有来源和仓库，仅共用数据库连接配置。 */
    @Bean PaperStore paperStore() { return new PaperStore(databaseEnvironment()); }

    /** 全文与元数据共用连接配置和 arXiv 锁，缓存目录由服务确定。 */
    @Bean PdfCache pdfCache() { return new PdfCache(); }
    @Bean FullTextStore fullTextStore(PdfCache cache) { return new FullTextStore(databaseEnvironment(),cache); }

    /** 会员服务只与固定官方端点通信；凭据位于当前系统用户的私有目录。 */
    @Bean PlanHttp planHttp() { return new PlanHttp(); }
    @Bean PlanSession planSession(PlanHttp http) {
        var vault=new PlanVault(Path.of(System.getProperty("user.home"),".research-radar-chatgpt"));
        return new PlanSession(vault,http,java.net.URI.create("https://auth.openai.com"),uri -> {
            if (!java.awt.Desktop.isDesktopSupported()) throw new IOException("需要桌面浏览器");
            java.awt.Desktop.getDesktop().browse(uri);
        });
    }
    @Bean ChatGptProvider planProvider(PlanSession sessions,PlanHttp http) {
        return new ChatGptProvider(sessions,http);
    }
    /** 显式注入五个服务实例，每个密钥只进入与该环境变量对应的实例。 */
    @Bean ProviderRegistry providers(ChatGptProvider member,PlanHttp http) {
        return new ProviderRegistry(member,
                new ApiKeyProvider(ProviderId.OPENAI,System.getenv(ProviderId.OPENAI.variable),http),
                new ApiKeyProvider(ProviderId.DEEPSEEK,System.getenv(ProviderId.DEEPSEEK.variable),http),
                new LocalProvider(ProviderId.OLLAMA,System.getenv("RADAR_OLLAMA_BASE_URL"),null,http),
                new LocalProvider(ProviderId.VLLM,System.getenv("RADAR_VLLM_BASE_URL"),System.getenv(ProviderId.VLLM.variable),http));
    }
    @Bean AnalysisHistory analysisHistory() { return new AnalysisHistory(databaseEnvironment()); }
    /** 两类 AI 任务共用单一许可，设置页的推理测试同样占用它。 */
    @Bean java.util.concurrent.Semaphore inferenceAdmission() { return new java.util.concurrent.Semaphore(1); }
    @Bean AnalysisJobs analysisJobs(ProviderRegistry provider,FullTextStore full,AnalysisHistory history,
                                    java.util.concurrent.Semaphore inferenceAdmission) {
        return new AnalysisJobs(provider,full,history,inferenceAdmission);
    }
    @Bean ResearchOpportunityStore researchOpportunityStore() { return new ResearchOpportunityStore(databaseEnvironment()); }
    @Bean ResearchEvidenceStore researchEvidenceStore(ResearchOpportunityStore store) { return new ResearchEvidenceStore(store); }
    @Bean ResearchJobs researchJobs(ProviderRegistry provider,ResearchOpportunityStore store,
                                    java.util.concurrent.Semaphore inferenceAdmission,Clock clock) {
        return new ResearchJobs(provider,store,inferenceAdmission,clock);
    }

    /** 论文端点和真实 UTC 时钟在测试装配时可独立替换。 */
    @Bean ArxivScan paperSource() { return new ArxivScan(); }
    @Bean Clock paperClock() { return Clock.systemUTC(); }

    /** @return 与 CLI 相同的两个正式客户端、词表和分页业务，调用时才发出网络请求 */
    @Bean
    SourcesScanCommand scanCommand() {
        return new SourcesScanCommand(new ZenodoSource(new ZenodoClient()), new DataCiteSource(new DataCiteClient()),
                Path.of("config", "keywords.txt"));
    }

    /** @return 与 CLI 共用的数据库存储适配器，扫描与恢复按操作各开连接 */
    @Bean
    PostgresHistoryStore historyStore() { return new PostgresHistoryStore(databaseEnvironment()); }

    /** 统一与现有三个手动入口共享一个后台采集位置。 */
    @Bean ScanAdmission scanAdmission() { return new ScanAdmission(); }

    /** 只装配依赖。统一账本和各来源都在显式操作时才访问。 */
    @Bean ScanConsole scanConsole(SourcesScanCommand datasets, PostgresHistoryStore history, ArxivScan arxiv,
                                  PaperStore papers, WebResourceController.ResourceSources sources, ResourceStore resources,
                                  Clock clock) {
        return new ScanConsole(databaseEnvironment(), datasets, history, arxiv, papers, sources.sources(), resources, DATA, clock);
    }

    /** @param command 共用的双源业务 @param repository 前置条件只读探针 @param store 正式数据库后端
     * @return 容器关闭时调用 close 的本进程唯一任务服务 */
    @Bean(destroyMethod = "close")
    ScanTaskService scanTasks(SourcesScanCommand command, WebRepository repository, PostgresHistoryStore store, ScanAdmission admission) {
        var clock = Clock.systemUTC();
        return new ScanTaskService(DATA, clock, 100, admission, run -> {
            // Web 不把 CLI 的异常原文送到容器日志；状态来自记录器而非文本解析。
            try (var quiet = new PrintStream(OutputStream.nullOutputStream())) {
                run.step(ScanStatus.Stage.PRECONDITION);
                try {
                    repository.health();
                } catch (SQLException | IOException failure) {
                    run.failed(ScanStatus.Stage.PRECONDITION, "数据库未就绪");
                    run.finish(null, 1, quiet, quiet);
                    return;
                }
                command.execute(store, run, clock, quiet, quiet);
            }
        });
    }
}
