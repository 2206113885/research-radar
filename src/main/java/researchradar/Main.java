/*
 * 控制台模块：分派本地命令、Zenodo 原文查询与扫描，以及 DataCite 和双源只读预览。
 */
package researchradar;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import researchradar.filter.DatasetFilter;
import researchradar.model.Dataset;
import researchradar.model.DatasetCatalog;
import researchradar.store.DatasetStore;

/**
 * Research Radar 的命令行入口。这里决定演示哪些数据、用什么标签展示；
 * 领域类只关心一条记录本身，因此修改界面文字只需调整入口一侧。
 */
public final class Main {
    /** 本地存储命令和 Zenodo 扫描使用同一份历史，相对路径按启动 JVM 的工作目录解析。 */
    private static final Path HISTORY_FILE = Path.of("data", "datasets.properties");
    /** 多源推荐历史独立于六字段 Properties。 */
    private static final Path CANDIDATES = Path.of("data", "history-v2.json");
    /** 扫描专用的用户词表。改变工作目录可以分别管理不同研究主题及其历史。 */
    private static final Path KEYWORD_FILE = Path.of("config", "keywords.txt");

    /** 入口只使用静态方法，隐藏构造方法可以避免创建无用途的 Main 对象。 */
    private Main() {
    }

    /**
     * 运行用户指定的命令，将失败状态交还给操作系统。
     * @param args Java 启动器传入的参数，每个数组元素对应主类名后的一个参数
     */
    public static void main(String[] args) {
        int code = run(args, new ZenodoClient(), new DataCiteClient(), Clock.systemUTC());
        if (code != 0) {
            System.exit(code);
        }
    }

    /** 分派命令并返回状态。两个客户端在构造时只保存配置，离线测试可替换为本机端点。
     * @param args 真实启动参数
     * @param zenodo Zenodo 生产客户端或回环端点
     * @param dataCite DataCite 生产客户端或回环端点
     * @param clock 正式入口使用系统 UTC 时钟，固定响应测试可以沿用同一组历史边界
     * @return 成功或打印用法为 0，联网、配置或存储失败为 1 */
    static int run(String[] args, ZenodoClient zenodo, DataCiteClient dataCite, Clock clock) {
        if (args.length > 0 && args[0].equals("--scan-console"))
            return ScanConsoleCli.run(args, new SourcesScanCommand(new ZenodoSource(zenodo), new DataCiteSource(dataCite),
                    KEYWORD_FILE), System.getenv(), CANDIDATES.getParent(), clock);
        // 先分派需要 Run ID 的命令，参数错误不能意外进入关键词筛选。
        if (args.length > 0 && DatabaseCommand.BY_ID.contains(args[0])) {
            if (args.length != 2 || args[1].isBlank()) {
                System.err.println("用法：" + args[0] + " <run-id>");
                return 1;
            }
            return DatabaseCommand.run(args[0], args[1], CANDIDATES, System.getenv(), System.out, System.err);
        }
        if (args.length > 1 || (args.length == 1 && args[0].isBlank())) {
            System.out.println("用法：java -jar target/research-radar-0.4.10.1-all.jar [关键词 | --save-demo | --list-saved | --fetch-zenodo | --scan-zenodo | --scan-datacite | --preview-sources | --scan-sources-preview | --scan-sources | --scan-sources-db | --scan-arxiv | --scan-github | --scan-huggingface | --scan-console | --list-candidates | --import-legacy | --db-check | --db-init | --db-import-history | --db-list | --db-upgrade | --db-list-runs | --db-run <run-id> | --db-recover-report <run-id>]");
            System.out.println("不传参数展示全部记录；筛选时请传入一个非空白关键词。");
            return 0;
        }

        // 只有显式数据库命令才读取连接配置。迁移和数据库列表独立于双源采集。
        if (args.length == 1 && DatabaseCommand.COMMANDS.contains(args[0])) {
            return DatabaseCommand.run(args[0], CANDIDATES, System.getenv(), System.out, System.err);
        }

        // 两条资源命令各自完成网络采集和数据库提交，失败事件返回非零状态。
        for (var source : ResourceSource.values()) {
            if (args.length == 1 && args[0].equals("--scan-" + source.slug)) {
                var id = java.util.UUID.randomUUID();
                try {
                    var event = new ResourceStore(System.getenv()).scan(new ResourceScanner(source),clock,id);
                    System.out.println(HistoryDatabase.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(event));
                    return event.outcome.equals("失败") ? 1 : 0;
                } catch (IOException | java.sql.SQLException | IllegalArgumentException failure) {
                    System.err.println("资源扫描 " + id + " 未获得数据库提交确认，请核对模型 6 和连接配置");
                    return 1;
                }
            }
        }

        // 论文扫描独立成批提交，数据集客户端和历史路径均不参与。
        if (args.length == 1 && args[0].equals("--scan-arxiv")) {
            var id = java.util.UUID.randomUUID();
            try {
                var result = new PaperStore(System.getenv()).scan(new ArxivScan(), clock, id);
                System.out.println(HistoryDatabase.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(result));
                return result.outcome.equals("已提交") ? 0 : 1;
            } catch (IOException | java.sql.SQLException | IllegalArgumentException failure) {
                System.err.println("论文扫描 " + id + " 未获提交确认：" + failure.getMessage());
                return 1;
            }
        }

        // 原文命令只打印已通过状态检查的响应，扫描命令另有自己的解析与保存流程。
        if (args.length == 1 && args[0].equals("--fetch-zenodo")) {
            return runZenodoCommand(zenodo, System.out, System.err);
        }

        if (args.length == 1 && args[0].equals("--scan-zenodo")) {
            var scan = new ZenodoScanCommand(zenodo, new DatasetStore(HISTORY_FILE), KEYWORD_FILE);
            return scan.run(new ScanWindow(clock.instant()), System.out, System.err);
        }

        if (args.length == 1 && (args[0].equals("--list-candidates") || args[0].equals("--import-legacy"))) {
            var store = new CandidateHistoryStore(CANDIDATES);
            try {
                if (args[0].equals("--import-legacy")) {
                    System.out.println("旧记录导入成功：新增 " + store.importLegacy(HISTORY_FILE));
                } else {
                    CandidateHistoryReport.list(store.load(), System.out);
                }
                return 0;
            } catch (IOException failure) {
                System.err.println("候选历史操作失败：" + failure.getMessage());
                return 1;
            }
        }

        if (args.length == 1 && (args[0].equals("--scan-sources-preview") || args[0].equals("--scan-sources")
                || args[0].equals("--scan-sources-db"))) {
            var preview = new SourcesScanCommand(new ZenodoSource(zenodo), new DataCiteSource(dataCite), KEYWORD_FILE);
            HistoryRepository store = switch (args[0]) {
                case "--scan-sources" -> new CandidateHistoryStore(CANDIDATES);
                case "--scan-sources-db" -> new PostgresHistoryStore(System.getenv());
                default -> null;
            };
            return preview.run(store, Path.of("data"), args[0], clock, System.out, System.err);
        }

        if (args.length == 1 && args[0].equals("--preview-sources")) {
            var preview = new SourcePreviewCommand(new ZenodoSource(zenodo), new DataCiteSource(dataCite), KEYWORD_FILE);
            return preview.run(new ScanWindow(clock.instant()), System.out, System.err);
        }

        if (args.length == 1 && args[0].equals("--scan-datacite")) {
            // 预览入口只传入词表和客户端，历史路径只在有存储职责的命令中使用。
            var preview = new DataCiteScanCommand(dataCite, KEYWORD_FILE);
            return preview.run(new ScanWindow(clock.instant()), System.out, System.err);
        }

        // 两个本地历史命令沿用原有存储，均可在离线环境中运行。
        if (args.length == 1 && (args[0].equals("--save-demo") || args[0].equals("--list-saved"))) {
            try {
                runStoreCommand(args[0], new DatasetStore(HISTORY_FILE));
            } catch (IOException failure) {
                System.err.println("数据集存储失败（" + HISTORY_FILE + "）：" + failure.getMessage());
                return 1;
            }
            return 0;
        }

        DatasetCatalog catalog = createDemoCatalog();
        List<Dataset> records = catalog.getDatasets();
        System.out.println("Research Radar V0.4.10.1 | 模拟数据");
        if (args.length == 1) {
            String keyword = args[0].strip();
            // 保留用户输入的大小写用于回显，匹配时使用的小写形式由筛选器管理。
            System.out.println("关键词：" + keyword);
            records = new DatasetFilter(keyword).filter(records);
            System.out.println("匹配数量：" + records.size());
            if (records.isEmpty()) {
                System.out.println("没有匹配的数据集。");
            }
        }

        // 两种展示方式共用详情格式。目录保存全部记录，筛选后仍能从中读到原总数。
        for (Dataset dataset : records) {
            System.out.println(formatDataset(dataset));
        }
        System.out.println("数据集总数：" + catalog.size());
        return 0;
    }

    /**
     * 将一次查询的结果送到控制台，使用返回码让测试也能观察失败，不必退出测试 JVM。
     * @param client 负责发送查询和检查状态的客户端
     * @param out 成功时输出状态行与正文的流
     * @param err 失败时输出诊断的流
     * @return 成功为 0，请求失败为 1
     */
    static int runZenodoCommand(ZenodoClient client, PrintStream out, PrintStream err) {
        try {
            HttpResponse<String> response = client.fetch();
            out.println("HTTP " + response.statusCode());
            // 使用 print 保留原始正文，末尾是否有换行由服务端决定。
            out.print(response.body());
            return 0;
        } catch (IOException failure) {
            err.println(failure.getMessage());
            return 1;
        }
    }

    /**
     * 从磁盘恢复历史，或把本轮发现的三条模拟记录合并到历史中。
     * @param command 已识别的存储命令
     * @param store 指向本地文件的存储对象
     * @throws IOException 读写失败或历史格式错误，交给入口报告并退出
     */
    private static void runStoreCommand(String command, DatasetStore store) throws IOException {
        if (command.equals("--save-demo")) {
            // 只有保存成功才输出统计；新增和重复都是本次输入的计数。
            DatasetStore.SaveResult result = store.mergeAndSave(createDemoCatalog().getDatasets());
            System.out.println("模拟数据合并完成");
            System.out.println("新增数量：" + result.added());
            System.out.println("重复数量：" + result.duplicates());
            System.out.println("保存后的总数：" + result.total());
            return;
        }

        DatasetCatalog saved = store.load();
        System.out.println("Research Radar V0.4.10.1 | 已保存的记录");
        for (Dataset dataset : saved.getDatasets()) {
            System.out.println(formatDataset(dataset));
        }
        System.out.println("数据集总数：" + saved.size());
    }

    /**
     * 按演示顺序构建三条本地模拟记录，供展示、筛选和保存共用。
     * @return 本次运行独立使用的内存目录
     */
    private static DatasetCatalog createDemoCatalog() {
        DatasetCatalog catalog = new DatasetCatalog();
        // 每次先构造一条完整记录，再把引用交给目录。日期和地址都是本地创建的值。
        catalog.add(new Dataset(
                "DEMO-001",
                "代码审查评论样本",
                "用于演示的虚构记录，描述一次代码审查中的评论。",
                "本地模拟目录",
                LocalDate.of(2026, 12, 1),
                URI.create("https://example.org/datasets/demo-001")
        ));
        catalog.add(new Dataset(
                "DEMO-002",
                "构建日志样本",
                "用于演示的虚构记录，描述一次持续集成构建的日志。",
                "本地模拟目录",
                LocalDate.of(2026, 12, 1),
                URI.create("https://example.org/datasets/demo-002")
        ));
        catalog.add(new Dataset(
                "DEMO-003",
                "缺陷报告样本",
                "用于演示的虚构记录，描述一次缺陷报告的处理经过。",
                "本地模拟目录",
                LocalDate.of(2026, 12, 2),
                URI.create("https://example.org/datasets/demo-003")
        ));

        return catalog;
    }

    /**
     * 按固定顺序将六项信息排成多行文字。包内测试可以直接检查结果。
     * @param dataset 已构造的数据集记录
     * @return 带中文标签的详情文本，末行没有行尾换行符
     * @throws NullPointerException 传入空引用，无法读取字段时抛出
     */
    static String formatDataset(Dataset dataset) {
        // 只在组织详情时加入阅读提示，筛选器与存储读取的始终是领域对象的原值。
        String description = dataset.hasDescription() ? dataset.getDescription() : "未提供";
        // 每一行通过 getter 读取字段。连接日期和 URI 时 Java 会使用它们的字符串表示。
        // join 只在相邻行之间插入当前系统的换行符；最终输出的行尾由 println 补上。
        return String.join(System.lineSeparator(),
                "ID：" + dataset.getId(),
                "标题：" + dataset.getTitle(),
                "描述：" + description,
                "数据来源：" + dataset.getSource(),
                "发布日期：" + dataset.getPublicationDate(),
                "数据集链接：" + dataset.getLink());
    }
}
