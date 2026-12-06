/* 多源控制台：在一个词表和窗口中分页，按来源隔离错误，最后输出内存身份组。 */
package researchradar;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import researchradar.filter.DatasetFilter;
import researchradar.ScanStatus.Stage;

/** 组合两个来源与本地配置，由入口选择只读预览或双端成功后的事务提交。
 * @param first 第一发现渠道
 * @param second 第二发现渠道
 * @param keywordFile 启动目录内的词表覆盖文件 */
record SourcesScanCommand(DatasetSource first, DatasetSource second, Path keywordFile) {
    /** 从命令配置确定窗口；正式扫描在校验之前就取得自己的运行标识。
     * @param directory 运行日志与简报的共同父目录
     * @param command 本轮 CLI 命令，保存在运行日志以识别后端
     * @param store 预览传 null，正式扫描传历史存储
     * @param clock 运行时钟
     * @param out 分页和提交结果
     * @param err 错误诊断
     * @return 本轮退出状态 */
    int run(HistoryRepository store, Path directory, String command, Clock clock, PrintStream out, PrintStream err) {
        var run = store == null ? null : new ScanRun(directory, command, clock);
        return execute(store, run, clock, out, err);
    }

    /** CLI 与后台线程的共同入口；调用者在安排执行前即可取得正式运行的标识。
     * @param store 历史后端，预览传空 @param run 正式扫描记录器，预览传空
     * @param clock 统一时钟 @param out 人类可读进度 @param err 控制台诊断 @return CLI 退出码 */
    int execute(HistoryRepository store, ScanRun run, Clock clock, PrintStream out, PrintStream err) {
        if (run != null) {
            out.println("运行标识：" + run.id);
            run.step(Stage.CONFIGURATION);
        }
        ScanWindow window;
        try {
            String end = System.getProperty("researchradar.preview.windowEnd");
            window = new ScanWindow(end == null ? clock.instant() : Instant.parse(end));
            window.start(); // 校验极端时间是否还能回溯 168 小时。
        } catch (DateTimeException invalid) {
            String message = "多源扫描窗口截止时间无效：" + invalid.getMessage();
            err.println(message);
            if (run == null) return 1;
            run.failed(Stage.CONFIGURATION, message);
            return run.finish(null, 1, out, err);
        }
        int code = scan(window, out, err, store, clock, run);
        return run == null ? code : run.finish(window, code, out, err);
    }

    /** 采集并在双端成功后依次提交历史、发布简报，遇错只停止尚未执行的步骤。
     * @param window 已验证的统一查询窗口
     * @param out 分页及业务结果
     * @param err 失败诊断
     * @param store 仅正式扫描使用的历史存储
     * @param clock 生成历史观察时间的时钟
     * @param run 正式扫描的记录器，预览为 null
     * @return 所选操作全部完成返回零 */
    private int scan(ScanWindow window, PrintStream out, PrintStream err, HistoryRepository store,
                     Clock clock, ScanRun run) {
        KeywordConfig config;
        try {
            config = KeywordConfig.load(keywordFile);
        } catch (IOException failure) {
            if (run != null) run.failed(Stage.CONFIGURATION, failure.getMessage());
            err.println("多源扫描配置失败：" + failure.getMessage());
            return 1;
        }
        return scanConfigured(window, out, err, store, clock, run, List.of(first, second), config);
    }

    /** 统一控制台复用同一比较、提交和简报流程，只把实际选择的单来源交给本次事件。 */
    ScanStatus scanOne(DatasetSource source, KeywordConfig config, ScanWindow window, Clock clock,
                       HistoryRepository store, ScanRun run, PrintStream quiet) {
        run.sources.keySet().retainAll(List.of(source.channel().label));
        int code = scanConfigured(window, quiet, quiet, store, clock, run, List.of(source), config);
        run.finish(window, code, quiet, quiet);
        return run.status();
    }

    /** 配置由入口固定，逐页采集与事务处理不再读取词表。 */
    private static int scanConfigured(ScanWindow window, PrintStream out, PrintStream err, HistoryRepository store,
                                      Clock clock, ScanRun run, List<DatasetSource> selected, KeywordConfig config) {
        out.println("Research Radar V0.4.10.2 | " + (store == null ? "双源有界分页只读预览" : "双源推荐候选扫描"));
        out.println("UTC 闭区间：" + window.start() + " 至 " + window.end());
        out.println("关键词配置来源：" + config.source());
        var keywords = config.filter().keywords();
        if (run != null) run.keywords = keywords;
        out.println("启用关键词：" + String.join("、", keywords));
        var groups = new CandidateGroups();
        int successes = 0;
        for (var source : selected) {
            if (Thread.currentThread().isInterrupted()) {
                err.println("线程已中断，停止后续来源采集");
                break;
            }
            if (run != null) run.collecting(source.channel().label);
            var requests = run != null && selected.size() == 1 ? run.consoleRequests : null;
            var outcome = collect(source, config.filter(), keywords, window, groups, out, err, requests);
            if (run != null) run.collected(source.channel().label, outcome);
            if (outcome.succeeded()) {
                successes++;
            }
        }
        out.printf("%n成功来源 %d/%d%s。以下分组仅使用成功批次，尚未比较历史。%n",
                successes, selected.size(), successes == selected.size() ? "" : "，预览不完整");
        var result = groups.result();
        CandidateGroups.print(result, out);
        if (successes != selected.size() || Thread.currentThread().isInterrupted()) {
            if (run != null) {
                run.failed(Stage.COLLECTION, "采集未完成，本次未提交多源历史");
                err.println("仅展示只读结果，本次未提交多源历史");
            }
            return 1;
        }
        if (run != null) {
            run.step(Stage.STORAGE);
            HistoryComparison committed;
            try {
                committed = store.save(result, clock, run, window);
            } catch (HistoryRepository.CommittedCleanupFailure failure) {
                // COMMIT 已收到成功回复，关闭会话失败仍应按同一次比较发布简报和计数。
                committed = failure.result;
                run.failed(Stage.CLEANUP, failure.getMessage());
                err.println(run.error);
            } catch (IOException failure) {
                run.storageFailed(failure);
                err.println("候选历史保存失败：" + failure.getMessage());
                return 1;
            }
            run.committed(committed);
            CandidateHistoryReport.saved(committed, out);
            try {
                run.publish(store, committed, window, out);
            } catch (IOException failure) {
                String message = "历史已提交，" + (failure instanceof HistoryRepository.UnconfirmedPublication
                        ? "" : "简报发布失败：") + failure.getMessage();
                run.failed(Stage.REPORT, message);
                err.println(message);
                return 1;
            }
        }
        return run != null && run.error != null ? 1 : 0;
    }

    /** 一个来源暂存全部发现，只有自然到末页或预算耗尽才向 groups 交付。
     * @param source 负责构造请求及解释平台字段的适配器
     * @param keywords 只提取一次的有序请求词表
     * @param filter 本次唯一词表生成的筛选器
     * @param window 各页共享的创建窗口
     * @param groups 接收成功批次的索引
     * @param out 每一页的计数和跳过证据
     * @param err 失败页的错误原因
     * @return 来源状态、已核验的页级证据及请求开销 */
    private static ScanRun.Source collect(DatasetSource source, DatasetFilter filter, List<String> keywords,
                                          ScanWindow window, CandidateGroups groups, PrintStream out, PrintStream err,
                                          List<String> requestLog) {
        var pagination = new Pagination(source.maxPages());
        var budget = new RequestBudget(out, requestLog);
        var batch = new ArrayList<CandidateGroups.Observation>();
        int raw = 0;
        int requests = 0;
        int hitRows = 0;
        String label = source.channel().label;
        out.printf("%n%s（%s），每页 %d 条，预算 %d 页%n", label, source.channel().createdEvent,
                source.pageSize(), source.maxPages());
        try {
            while (pagination.needsPage()) {
                requests++;
                var numbered = source.fetchPage(keywords, window, requests, budget);
                budget.remaining();
                var page = numbered.page();
                pagination.accept(requests, source.pageSize(), page.received(), page.total(),
                        page.exact(), numbered.next(), numbered.members());
                raw += page.received();
                out.printf("第 %d 页：平台%s%d，实收 %d，有效 %d，跳过 %d%n", requests,
                        page.exact() ? " " : "至少 ", page.total(), page.received(),
                        page.candidates().size(), page.skipped().size());
                for (String reason : page.skipped()) {
                    out.printf("  第 %d 页%s%n", requests, reason);
                }
                for (var row : page.candidates()) {
                    var reasons = filter.matchingKeywords(row.titles(), row.descriptions());
                    if (!reasons.isEmpty()) {
                        hitRows++;
                    }
                    batch.add(new CandidateGroups.Observation(row, reasons));
                }
            }
            budget.remaining();
        } catch (IOException failure) {
            err.printf("%s 查询失败：第 %d 页：%s%n", label, requests, failure.getMessage());
            out.printf("请求 %d 页，已核验页实收 %d，有效 %d，跳过 %d，命中记录 %d。批次不完整，排除于分组。%n",
                    budget.pages(), raw, batch.size(), raw - batch.size(), hitRows);
            out.println("已观测平台计数：" + pagination.totalText());
            if (pagination.hasConflictingNext()) {
                out.println("分页证据冲突：已见不同 ID 数达到精确总数后仍有 next，覆盖无法核实");
            }
            return new ScanRun.Source("失败", budget.pages(), budget.attempts(), budget.retries(),
                    raw, batch.size(), pagination.snapshot(), failure.getMessage());
        } finally {
            budget.print();
        }
        groups.add(batch);
        out.printf("%s 查询成功：请求 %d 页，平台总数 %s，实收 %d，有效 %d，跳过 %d，命中记录 %d%n",
                label, requests, pagination.totalText(), raw, batch.size(), raw - batch.size(), hitRows);
        pagination.printCoverage(out, requests);
        return new ScanRun.Source("成功", budget.pages(), budget.attempts(), budget.retries(),
                raw, batch.size(), pagination.snapshot(), null);
    }
}
