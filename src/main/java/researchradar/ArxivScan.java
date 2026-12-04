/* 论文采集用例。远端查询和本地复核共享同一窗口与配置，整批成功后才交给数据库。 */
package researchradar;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.io.PrintStream;
import java.net.URI;
import java.nio.file.Path;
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
    static final int SIZE = 25, PAGES = 12;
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
        this(ENDPOINT, ArxivAccess.DEFAULT_LOCK,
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
    /** 本轮实际入选的每个版本，与事务开始时该基础身份已有的版本集合比较。 */
    record VersionObservation(String baseId, int version, String kind) {}
    /** 本轮可持久化证据。请求列表含重试；成功、失败都能记录已完成的页。 */
    static final class Evidence {
        /** 唯一事件标识及本轮 UTC 窗口。 */
        public final UUID id;
        public final Instant startedAt, windowStart, windowEnd;
        /** 请求原址按实际尝试顺序保存，同一逻辑页重试时重复出现。 */
        public final List<String> requests = new ArrayList<>();
        /** 完整解析的页、数据库比较得到的身份及有界重试的原因。 */
        public final List<Discovery> discoveries = new ArrayList<>();
        public final List<VersionObservation> versionObservations = new ArrayList<>();
        public String retryLog = "";
        public final List<PageCount> pages = new ArrayList<>();
        /** 前两项按 entry 计数；后三项按基础编号互斥计数。 */
        public int valid, matched, fresh, known, changed;
        /** 经核对页偏移后的访问位置数、不同版本数和不同入选版本数。重复 entry 仍计入 matched。 */
        public int visitedPositions, distinctVersions, selectedVersions;
        /** 最近一页报告的总数。无可信分母时，剩余位置保持未知。 */
        public Integer platformTotal, remainingPositions;
        /** 即使最后因超时或页数预算结束，也保留此前观察到的索引变化。 */
        public boolean paginationDrift, coverageComplete;
        public String outcome = "采集中";
        public String reason = "";
        /** 从同一时钟读数推导检索起止点，ID 用于提交后核对。 */
        Evidence(UUID id, ScanWindow window) {
            this(id, window, window.end());
        }

        /** 控制台保留真实扫描开始和任意历史查询边界。 */
        Evidence(UUID id, ScanWindow window, Instant startedAt) {
            this.id = id;
            this.startedAt = startedAt;
            windowStart = window.start();
            windowEnd = window.end();
        }
    }

    /** 读取并固定本轮的本地论文词表。 */
    KeywordConfig configuration() throws IOException {
        return KeywordConfig.load(keywords, "researchradar/paper-keywords.txt");
    }

    /** 平台按分钟筛选首次提交，精确毫秒边界在读取论文时复核。 */
    static String query(ScanWindow window, List<String> words) throws IOException {
        for (var word : words) {
            if (!word.matches("[\\p{L}\\p{N} ./+#_-]{1,100}"))
                throw new IOException("论文关键词含不支持的查询字符或超过 100 字符");
        }
        String fields = words.stream().map(w -> "(ti:\"" + w + "\" OR abs:\"" + w + "\")")
                .collect(Collectors.joining(" OR "));
        String cats = CROSS.stream().map(c -> "cat:" + c).collect(Collectors.joining(" OR "));
        var upperMinute = window.end().truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
        if (!upperMinute.equals(window.end())) upperMinute = upperMinute.plusSeconds(60);
        return "(cat:cs.SE OR ((" + cats + ") AND (" + fields + "))) AND submittedDate:["
                + MINUTE.format(window.start()) + " TO " + MINUTE.format(upperMinute) + "]";
    }

    /** 查询和预览共用编码及长度预算。 */
    String parameters(ScanWindow window, List<String> words) throws IOException {
        String params = "search_query=" + MetadataHttpClient.encodeParameter(query(window, words))
                + "&sortBy=submittedDate&sortOrder=descending&max_results=" + SIZE;
        if (endpoint.toString().length() + 1 + params.length() > 7800)
            throw new IOException("论文词表编码后超过查询长度预算");
        return params;
    }

    /** 原有论文命令在采集开始时读取一次词表。 */
    List<ArxivPaper> collect(ScanWindow window, Evidence evidence) throws IOException {
        return collect(window, evidence, configuration().filter().keywords());
    }

    /** 使用已固定的词表和窗口，仅成功批次可交付数据库。 */
    List<ArxivPaper> collect(ScanWindow window, Evidence evidence, List<String> words) throws IOException {
        String base = endpoint + "?" + parameters(window, words);
        var retries = new ByteArrayOutputStream();
        try (var log = new PrintStream(retries, true, StandardCharsets.UTF_8)) {
            return ArxivAccess.locked(lock, () -> {
                var budget = new RequestBudget(log);
                var http = new MetadataHttpClient("arXiv", MetadataHttpClient.REQUEST_TIMEOUT);
                return collectPages(window, words, evidence, start -> {
                    var uri = URI.create(base + "&start=" + start);
                    int before = budget.attempts();
                    try {
                        var response = budget.get(http, uri, "application/atom+xml", () -> ArxivAccess.awaitInterval(budget));
                        var page = ArxivAtom.parse(response.body());
                        budget.remaining();
                        return page;
                    } finally {
                        // 以真正进入传输层的次数记 URI，等待超时的尝试不会生成虚假的请求记录。
                        for (int n = before; n < budget.attempts(); n++) evidence.requests.add(uri.toString());
                    }
                });
            });
        } finally {
            evidence.retryLog = retries.toString(StandardCharsets.UTF_8);
        }
    }

    /** 从本机计算的零基偏移获取一页。固定样本可独立验证长序列的覆盖统计。 */
    interface PageReader {
        ArxivAtom.Page read(int start) throws IOException;
    }

    /** 对完整解析的页逐页核对位置，保留本地比较证据。失败时调用方仅提交运行证据。 */
    static List<ArxivPaper> collectPages(ScanWindow window, List<String> words, Evidence evidence,
                                         PageReader reader) throws IOException {
        var papers = new LinkedHashMap<String, ArxivPaper>();
        var seen = new HashSet<String>();
        for (int n = 0; n < PAGES; n++) {
            int start = evidence.visitedPositions;
            var page = reader.read(start);
            int count = page.papers().size();
            evidence.pages.add(new PageCount(page.start(), page.total(), count));
            evidence.paginationDrift |= evidence.platformTotal != null && evidence.platformTotal != page.total();
            evidence.platformTotal = page.total();
            if (page.start() != start || count > SIZE) {
                evidence.paginationDrift = true;
                evidence.remainingPositions = null;
                throw new IOException("arXiv 分页偏移或容量异常");
            }
            int distinctBefore = seen.size();
            for (var paper : page.papers()) {
                evidence.valid++;
                String key = paper.baseId() + "v" + paper.version();
                if (!seen.add(key)) evidence.paginationDrift = true;
                if (window.contains(Instant.parse(paper.published())) && matches(paper, words)) {
                    evidence.matched++;
                    papers.putIfAbsent(key, paper);
                }
            }
            evidence.visitedPositions += count;
            evidence.distinctVersions = seen.size();
            evidence.selectedVersions = papers.size();
            int left = page.total() - evidence.visitedPositions;
            evidence.paginationDrift |= left < 0 || count == 0 && left > 0;
            evidence.remainingPositions = evidence.paginationDrift ? null : left;
            if (count > 0 && seen.size() == distinctBefore) throw new IOException("arXiv 整页重放");
            if (left <= 0 || count == 0) {
                evidence.coverageComplete = !evidence.paginationDrift;
                evidence.reason = evidence.coverageComplete ? "达到本次查询返回的总数" : "有限覆盖：分页漂移或总数冲突";
                break;
            }
            evidence.reason = evidence.paginationDrift ? "有限覆盖：达到页数预算且存在分页漂移" : "有限覆盖：达到页数预算";
        }
        return List.copyOf(papers.values());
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
