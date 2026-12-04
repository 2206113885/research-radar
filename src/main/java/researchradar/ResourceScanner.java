/* 有界的公开科研资源采集。网络等待在事务外完成，失败仍留下已访问页证据。 */
package researchradar;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.JsonNode;

/** 一个实例可跨轮复用；计数、请求预算、窗口与身份集合均归当次 Run 所有。 */
final class ResourceScanner {
    /** 每条查询最多两页，每页最多 25 项。查询预算为 GitHub 12 条、Hub 8 条。 */
    static final int MAX_PAGES = 2;
    /** 平台决定查询和解析语义；端点和凭据在实例构造时一并固定。 */
    private final ResourceSource source;
    private final URI endpoint;
    private final String token;
    /** 每轮开始时重新读取的可选本地词表路径。 */
    private final Path words;
    /** 共享到本轮所有页和重试的最小请求间隔。 */
    private final Duration interval;

    /** 正式入口严格按来源绑定唯一站点和专属凭据。 */
    ResourceScanner(ResourceSource source) {
        this(source, source.endpoint, System.getenv(source.tokenVariable), Path.of("config", source.slug + "-keywords.txt"),
                Duration.ofMillis(source.intervalMillis));
    }

    /** 仅包内测试装配器可替换为回环服务。 */
    ResourceScanner(ResourceSource source, URI endpoint, String token, Path words, Duration interval) {
        if (!source.endpoint.equals(endpoint) && !("http".equals(endpoint.getScheme()) && "127.0.0.1".equals(endpoint.getHost())))
            throw new IllegalArgumentException("需要来源官方端点或测试回环端点");
        this.source = source;
        this.endpoint = endpoint;
        this.token = token;
        this.words = words;
        this.interval = interval;
    }

    /** 页数按实际解析的响应统计；总数只属于相应查询，多词间可能重叠。 */
    record Page(String term, String mode, int page, Long total, int received, boolean incomplete, Boolean next) {}
    /** 同一身份在本轮的多个命中，用有序集合保留各自的查询和字段。 */
    record Hit(ResourceRecord record, Set<String> matches) {}
    /** 每轮持久化的审计证据。hits 是待提交快照，与运行 JSON 分开存储。 */
    static final class Run {
        /** 同一运行号贯穿任务、事件和每个入库身份的观察外键。 */
        public final UUID id;
        public final ResourceSource source;
        public final Instant started, windowStart, windowEnd;
        /** 两个列表按请求发生次序排列，未收到响应的末次尝试只有请求参数。 */
        public final List<String> requests = new ArrayList<>(), statuses = new ArrayList<>();
        public final List<Page> pages = new ArrayList<>();
        public final Set<String> limits = new LinkedHashSet<>();
        public String outcome = "完成", reason = "";
        /** 前半组按输入位置计数；distinct 和三类存储统计按来源身份计数。 */
        public int visited, excluded, invalid, matched, distinctMatched, distinctPublic, fresh, changed, known;
        public long elapsedMillis;
        @JsonIgnore final Map<String,Hit> hits = new LinkedHashMap<>();
        /** 统一控制台的本轮身份清单，独立于旧事件投影。 */
        @JsonIgnore final List<ScanConsole.Item> items = new ArrayList<>();
        @JsonIgnore final Set<String> publicIds = new HashSet<>();
        /** 窗口取自同一个时钟读数，翻页和事务都不移动边界。 */
        Run(UUID id, ResourceSource source, ScanWindow window) {
            this(id, source, window, window.end());
        }

        /** 控制台的扫描起点由执行时钟决定，窗口独立保存。 */
        Run(UUID id, ResourceSource source, ScanWindow window, Instant started) {
            this.id = id;
            this.source = source;
            this.started = started;
            windowStart = window.start();
            windowEnd = window.end();
        }
    }

    /** @return 与旧命令共用的来源配置快照 */
    KeywordConfig configuration() throws IOException {
        return KeywordConfig.load(words, "researchradar/" + source.slug + "-keywords.txt");
    }

    /** 原有入口在工作开始时读取词表，配置错误仍写失败事件。 */
    Run collect(UUID id, ScanWindow window) {
        return collect(id, window, window.end());
    }

    /** 兼容入口仍自主读取配置，观察时刻与检索窗口分开。 */
    Run collect(UUID id, ScanWindow window, Instant started) {
        var run = new Run(id, source, window, started);
        try {
            return collect(run, window, configuration().filter().keywords());
        } catch (IOException failure) {
            run.outcome = "失败";
            run.reason = failure.getMessage();
            return run;
        }
    }

    /** 使用接纳时已固定的词表。失败时保留计数，舍弃待写入快照。 */
    Run collect(Run run, ScanWindow window, List<String> terms) {
        long start = System.nanoTime();
        try (var http = new ResourceHttp(source, endpoint, token, interval)) {
            for (var query : source.queries(terms, window)) scanQuery(http, query, window, run);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            run.outcome = "失败";
            run.reason = "采集已中断";
        } catch (IOException | IllegalArgumentException failure) {
            run.outcome = "失败";
            run.reason = failure instanceof IllegalArgumentException ? "配置或请求参数无效" : failure.getMessage();
        }
        run.elapsedMillis = (System.nanoTime() - start) / 1_000_000;
        run.distinctMatched = run.hits.size();
        run.distinctPublic = run.publicIds.size();
        if (run.outcome.equals("失败")) run.hits.clear();
        else if (!run.limits.isEmpty()) run.outcome = "有限覆盖";
        return run;
    }

    /** 逐页检查容量、分页漂移和平台自己的完整性声明。只合并已核对的公开身份。 */
    private void scanQuery(ResourceHttp http, ResourceSource.Query query, ScanWindow window, Run run)
            throws IOException, InterruptedException {
        String params = query.parameters();
        Long previous = null;
        var seenPages = new HashSet<String>();
        var seenIds = new HashSet<String>();
        int positions = 0;
        for (int page = 1; page <= MAX_PAGES; page++) {
            seenPages.add(params);
            var response = http.get(params, run);
            JsonNode root;
            try { root = HistoryDatabase.JSON.readTree(response.body()); }
            catch (IOException invalid) { throw new IOException("列表 JSON 无效"); }
            boolean github = source == ResourceSource.GITHUB_REPOSITORY;
            var items = github ? root.path("items") : root;
            if (!items.isArray() || items.size() > 25) throw new IOException("列表结构或页容量异常");
            Long total = null;
            boolean incomplete = false;
            if (github) {
                var count = root.path("total_count");
                if (!count.isIntegralNumber() || !count.canConvertToLong() || count.longValue() < 0
                        || !root.path("incomplete_results").isBoolean()) throw new IOException("缺少搜索覆盖证据");
                total = count.longValue();
                incomplete = root.get("incomplete_results").booleanValue();
                if (incomplete) run.limits.add("GitHub 声明 incomplete_results");
                if (total > 1000) run.limits.add("单条仓库搜索最多可访问 1000 项");
                if (previous != null && !previous.equals(total)) run.limits.add("分页期间平台总数漂移");
                previous = total;
            }
            int position = 0;
            for (var raw : items) {
                position++;
                run.visited++;
                ResourceRecord record;
                try { record = ResourceRecord.parse(source, raw); }
                catch (IOException malformed) { run.invalid++; run.limits.add("存在无法核验的记录"); continue; }
                if (record == null) { run.excluded++; continue; }
                run.publicIds.add(record.stableId());
                if (!seenIds.add(record.stableId())) run.limits.add("同一查询重复返回身份");
                String match = record.match(query, window);
                if (match != null) {
                    run.matched++;
                    var hit = run.hits.computeIfAbsent(record.stableId(), key -> new Hit(record, new LinkedHashSet<>()));
                    if (!hit.record().equals(record)) run.limits.add("同轮身份的元数据发生变化，保留首份快照");
                    hit.matches().add(match + " · " + query.mode() + " 第 " + page + " 页第 " + position + " 项");
                }
            }
            positions += items.size();
            String next;
            try { next = http.next(response.headers(), query, page); }
            catch (IOException unsafe) {
                run.pages.add(new Page(query.term(), query.mode(), page, total, items.size(), incomplete, null));
                throw unsafe;
            }
            run.pages.add(new Page(query.term(), query.mode(), page, total, items.size(), incomplete, next != null));
            if (total != null && ((next == null && positions != total) || (next != null && positions >= total)))
                run.limits.add("页末证据与平台总数不一致");
            if (next == null) break;
            if (seenPages.contains(next)) throw new IOException("分页游标重放");
            if (page == MAX_PAGES) run.limits.add("达到每查询两页预算");
            params = next;
        }
    }
}
