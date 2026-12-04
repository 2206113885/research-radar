/* 统一采集计划：冻结查询窗口、来源配置、平台策略和供用户确认的参数。 */
package researchradar;

import java.io.IOException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** 一份可显示、可持久化、可独立执行的查询说明。后台只消费这份值。 */
record ScanPlan(ScanWindow window, String zone, String strategyVersion, String depth, List<Strategy> sources) {
    /** 策略改变时递增版本，历史页面不据此自动推导缺口或跳过区间。 */
    static final String VERSION = "metadata-v1";
    /** 显式深度接口保留后续本地处理位置，本轮只启用元数据。 */
    static final String DEPTH = "METADATA";

    /** 枚举顺序同时决定后台串行顺序，标签和限制在预览和历史中沿用。 */
    enum Source {
        ZENODO("Zenodo", "仓储记录创建", "公开 Records 索引，分页预算、计数冲突或异常记录会限制覆盖"),
        DATACITE("DataCite", "DOI 记录创建", "公开可发现 DOI，分页预算、计数冲突或异常记录会限制覆盖"),
        ARXIV("arXiv", "论文首次提交", "分钟级查询，逐条复核精确窗口。仅 cs.SE 与指定交叉类别和关键词"),
        GITHUB("GitHub", "新仓库创建，既有仓库最新推送", "公开非 fork 仓库。仅当前索引和最新推送线索，推送不证明数据内容变化"),
        HUGGINGFACE("Hugging Face", "数据集仓库创建或最新修改", "按最新修改排序并在本地筛选日期。历史修改事件和已不可见仓库无法查询");

        /** 来源标签、平台时间字段含义与覆盖边界。 */
        final String label, semantics, limitation;

        /** @param label 显示名 @param semantics 采集事件 @param limitation 固有覆盖限制 */
        Source(String label, String semantics, String limitation) {
            this.label = label;
            this.semantics = semantics;
            this.limitation = limitation;
        }

        /** @return 本来源对应的旧仓库适配器，只供 GitHub 与 Hub 使用 */
        ResourceSource resource() {
            return switch (this) {
                case GITHUB -> ResourceSource.GITHUB_REPOSITORY;
                case HUGGINGFACE -> ResourceSource.HF_DATASET;
                default -> throw new IllegalStateException("不是仓库列表来源");
            };
        }

        /** @return 是否共用数据集身份与简报历史 */
        boolean dataset() { return this == ZENODO || this == DATACITE; }
    }

    /** 单来源的已编码首请求参数、逻辑页预算、公开说明和精确词表。后页与重试沿用适配器。 */
    record Strategy(Source source, String label, String semantics, String limitation, boolean bundled,
                    List<String> keywords, String keywordFingerprint, List<String> queries,
                    int pageSize, int pagesPerQuery) {
        /** 不把来源的临时列表交给后台修改。 */
        Strategy {
            keywords = List.copyOf(keywords);
            queries = List.copyOf(queries);
        }
    }

    /** 保存来源列表的稳定执行顺序。 */
    ScanPlan { sources = List.copyOf(sources); }

    /** Web 和 CLI 把相同的预设、ISO 日期或 ISO UTC 边界交到同一个解析入口。 */
    static ScanPlan prepare(String selected, String days, String first, String last, String zone, Clock clock,
                            SourcesScanCommand datasets, ArxivScan arxiv, Map<ResourceSource, ResourceScanner> resources)
            throws IOException {
        var now = clock.instant();
        ScanWindow window;
        try {
            if (!days.isEmpty() && (!first.isEmpty() || !last.isEmpty() || !zone.isEmpty()))
                throw new IllegalArgumentException("预设和自定义起止范围请择一使用");
            if (first.isEmpty() && last.isEmpty()) {
                if (!zone.isEmpty()) throw new IllegalArgumentException("日历时区只用于自定义日期");
                window = ScanWindow.recent(now, days.isEmpty() ? 7 : Integer.parseInt(days));
            } else if (!zone.isEmpty()) {
                window = ScanWindow.dates(LocalDate.parse(first), LocalDate.parse(last), ZoneId.of(zone));
            } else {
                window = new ScanWindow(Instant.parse(first), Instant.parse(last));
            }
        } catch (DateTimeException | NumberFormatException e) {
            throw new IllegalArgumentException("请输入有效的日期、时区、UTC 时刻或天数", e);
        }
        window.validate(now);
        var requested = selected.split(",", -1);
        if (requested.length > Source.values().length)
            throw new IllegalArgumentException("最多选择五个来源，每个来源只选一次");
        var order = java.util.EnumSet.noneOf(Source.class);
        for (var name : requested) {
            var source = Arrays.stream(Source.values()).filter(value -> value.name().equals(name)).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("请选择有效的扫描来源"));
            if (!order.add(source)) throw new IllegalArgumentException("来源不能重复选择");
        }
        var strategies = new ArrayList<Strategy>();
        // 数据集来源使用同一配置，确保预览期间文件变化也不会令两个来源读到不同词表。
        var datasetWords = order.stream().anyMatch(Source::dataset) ? KeywordConfig.load(datasets.keywordFile()) : null;
        for (var source : order) {
            var config = source.dataset() ? datasetWords
                    : source == Source.ARXIV ? arxiv.configuration() : resources.get(source.resource()).configuration();
            var words = config.filter().keywords();
            List<String> queries;
            int size;
            int pages;
            if (source.dataset()) {
                var adapter = source == Source.ZENODO ? datasets.first() : datasets.second();
                size = adapter.pageSize();
                pages = adapter.maxPages();
                queries = List.of(source == Source.ZENODO
                        ? ZenodoClient.scanParameters(KeywordQuery.createdWithin(words, window), 1)
                        : DataCiteClient.scanParameters(words, window, 1, true));
                if (queries.getFirst().length() > 7500)
                    throw new IllegalArgumentException("数据集词表编码后超过查询长度预算");
            } else if (source == Source.ARXIV) {
                size = ArxivScan.SIZE;
                pages = ArxivScan.PAGES;
                queries = List.of(arxiv.parameters(window, words) + "&start=0");
            } else {
                size = 25;
                pages = ResourceScanner.MAX_PAGES;
                queries = source.resource().queries(words, window).stream().map(ResourceSource.Query::parameters).toList();
            }
            strategies.add(new Strategy(source, source.label, source.semantics, source.limitation, config.bundled(),
                    words, Fingerprints.hex(HistoryDatabase.JSON.writeValueAsString(words)), queries, size, pages));
        }
        return new ScanPlan(window, zone.isEmpty() ? "UTC" : zone, VERSION, DEPTH, strategies);
    }
}
