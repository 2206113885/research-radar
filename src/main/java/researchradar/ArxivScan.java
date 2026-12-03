/* 论文采集用例。远端查询和本地复核共享同一窗口与配置，整批成功后才交给数据库。 */
package researchradar;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.io.PrintStream;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Collectors;

/** 独立于数据集的有界 arXiv 发现。实例只含固定依赖，每轮单独积累证据。 */
final class ArxivScan {
    /** 正式 HTTPS 端点；回环测试通过构造器注入。 */
    static final URI ENDPOINT = URI.create("https://export.arxiv.org/api/query");
    /** 跨类发现需同时满足题名或摘要关键词。 */
    static final List<String> CROSS = List.of("cs.AI", "cs.CL", "cs.LG", "cs.HC");
    /** 单页容量及逻辑页预算，总时限和重试另由 RequestBudget 控制。 */
    static final int SIZE = 25, PAGES = 4;
    /** API 接受分钟精度，返回后会用原始秒数再次核验 UTC 窗口。 */
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("uuuuMMddHHmm").withZone(ZoneOffset.UTC);
    /** 只有构造器决定请求地址，页面返回的链接不参与翻页。 */
    private final URI endpoint;
    /** 同一用户的 CLI 与工作台共用一把锁，与当前运行目录、数据库无关。 */
    private final Path lock;
    /** 当前运行目录的可选论文词表。 */
    private final Path keywords;

    /** 正式依赖：词表随运行目录变化，限速锁在用户目录保持固定。 */
    ArxivScan() {
        this(ENDPOINT, Path.of(System.getProperty("user.home"), ".research-radar-arxiv.lock"),
                Path.of("config", "paper-keywords.txt"));
    }

    /** 回环测试只替换地址和本地文件位置，沿用生产节流与解析流程。 */
    ArxivScan(URI endpoint, Path lock, Path keywords) {
        this.endpoint = endpoint;
        this.lock = lock;
        this.keywords = keywords;
    }

    /** 每页保存原始总数及实收条数，便于发现索引漂移。 */
    record PageCount(int start, int total, int received) {}
    /** 同一基础编号在本轮只出现一次，列出本轮返回并入选的版本号。 */
    record Discovery(String baseId, String kind, List<Integer> versions) {}
    /** 本轮可持久化证据。请求列表含重试；成功、失败都能记录已完成的页。 */
    static final class Evidence {
        /** 唯一事件标识及本轮 UTC 窗口。 */
        public final UUID id;
        public final Instant startedAt, windowStart;
        /** 请求原址按实际尝试顺序保存，同一逻辑页重试时重复出现。 */
        public final List<String> requests = new ArrayList<>();
        /** 完整解析的页、数据库比较得到的身份及有界重试的原因。 */
        public final List<Discovery> discoveries = new ArrayList<>();
        public String retryLog = "";
        public final List<PageCount> pages = new ArrayList<>();
        /** 前两项按 entry 计数；后三项按基础编号互斥计数。 */
        public int valid, matched, fresh, known, changed;
        public String outcome = "采集中";
        public String reason = "";
        /** 从同一时钟读数推导检索起止点，ID 用于提交后核对。 */
        Evidence(UUID id, ScanWindow window) {
            this.id = id;
            startedAt = window.end();
            windowStart = window.start();
        }
    }

    /** @return 可交付数据库的去重版本；出现错误时 evidence 保留诊断，调用方只提交失败事件。 */
    List<ArxivPaper> collect(ScanWindow window, Evidence evidence) throws IOException {
        var words = KeywordConfig.load(keywords, "researchradar/paper-keywords.txt").filter().keywords();
        for (var word : words) {
            if (!word.matches("[\\p{L}\\p{N} ./+#_-]{1,100}"))
                throw new IOException("论文关键词含不支持的查询字符或超过 100 字符");
        }
        String fields = words.stream().map(w -> "(ti:\"" + w + "\" OR abs:\"" + w + "\")")
                .collect(Collectors.joining(" OR "));
        String cats = CROSS.stream().map(c -> "cat:" + c).collect(Collectors.joining(" OR "));
        String query = "(cat:cs.SE OR ((" + cats + ") AND (" + fields + "))) AND submittedDate:["
                + MINUTE.format(window.start()) + " TO " + MINUTE.format(window.end()) + "]";
        String base = endpoint + "?search_query=" + MetadataHttpClient.encodeParameter(query)
                + "&sortBy=submittedDate&sortOrder=descending&max_results=" + SIZE;
        if (base.length() > 7800) throw new IOException("论文词表编码后超过查询长度预算");
        var retries = new ByteArrayOutputStream();
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS); var permit = channel.tryLock();
             var quiet = new PrintStream(retries, true, StandardCharsets.UTF_8)) {
            if (permit == null) throw new IOException("同用户的另一论文扫描正在进行");
            var budget = new RequestBudget(quiet);
            var http = new MetadataHttpClient("arXiv", MetadataHttpClient.REQUEST_TIMEOUT);
            var papers = new LinkedHashMap<String, ArxivPaper>();
            var seen = new HashSet<String>();
            int start = 0;
            boolean drift = false;
            for (int n = 0; n < PAGES; n++) {
                var uri = URI.create(base + "&start=" + start);
                var response = budget.get(http, uri, "application/atom+xml", () -> {
                    // 第一页也等待，保证上一进程刚释放锁时仍满足间隔。重试走同一入口。
                    if (budget.remaining().compareTo(Duration.ofSeconds(3)) <= 0) throw new IOException("限速等待超过总时限");
                    try { Thread.sleep(Duration.ofSeconds(3)); }
                    catch (InterruptedException stop) {
                        Thread.currentThread().interrupt();
                        throw new IOException("论文采集等待中断", stop);
                    }
                    evidence.requests.add(uri.toString());
                });
                var page = ArxivAtom.parse(response.body());
                int count = page.papers().size();
                evidence.pages.add(new PageCount(page.start(), page.total(), count));
                if (page.start() != start || count > SIZE) throw new IOException("arXiv 分页偏移或容量异常");
                int distinctBefore = seen.size();
                for (var paper : page.papers()) {
                    evidence.valid++;
                    String key = paper.baseId() + "v" + paper.version();
                    if (!seen.add(key)) drift = true;
                    if (window.contains(Instant.parse(paper.published())) && matches(paper, words)) {
                        evidence.matched++;
                        papers.putIfAbsent(key, paper);
                    }
                }
                if (count > 0 && seen.size() == distinctBefore) throw new IOException("arXiv 整页重放");
                start += count;
                drift |= page.total() != evidence.pages.getFirst().total() || start > page.total();
                if (start >= page.total() || count == 0) {
                    evidence.reason = drift || start != page.total() ? "有限覆盖：分页与平台总数不一致" : "达到本次查询返回的总数";
                    break;
                }
                evidence.reason = "有限覆盖：达到页数预算";
            }
            return List.copyOf(papers.values());
        } catch (OverlappingFileLockException busy) {
            throw new IOException("本机已有论文采集占用连接", busy);
        } finally {
            evidence.retryLog = retries.toString(StandardCharsets.UTF_8);
        }
    }

    /** cs.SE（含交叉收录）直接入选，其他监控类别同时检查题名及摘要的连续短语。 */
    private static boolean matches(ArxivPaper paper, List<String> words) {
        if (paper.categories().contains("cs.SE")) return true;
        if (paper.categories().stream().noneMatch(CROSS::contains)) return false;
        String title = normalize(paper.title()), summary = normalize(paper.summary());
        return words.stream().map(ArxivScan::normalize).anyMatch(w -> title.contains(w) || summary.contains(w));
    }

    /** arXiv 摘要常按列折行；只在比较时折叠空白，版本对象仍保留原文。 */
    private static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }
}
