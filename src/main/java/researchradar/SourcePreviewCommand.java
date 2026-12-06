/* 双源命令：以同一词表与窗口请求首页，输出成功页和跨页 DOI 配对证据。 */
package researchradar;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import researchradar.filter.DatasetFilter;

/** 两个来源通过构造参数传入；业务流程只认识接口，没有打开历史或锁的入口。
 * @param first 首页对照的第一个来源
 * @param second 首页对照的第二个来源
 * @param keywordFile 本次启动目录中的覆盖词表 */
record SourcePreviewCommand(DatasetSource first, DatasetSource second, Path keywordFile) {
    /** 共享同一份配置。一个来源失败仍查询另一来源，失败不能用零条成功结果代替。
     * @param window 入口读取一次时钟确定的闭区间
     * @param out 成功结果与预览范围
     * @param err 含来源名的失败诊断
     * @return 两个来源都成功时为 0，配置或任何来源失败为 1 */
    int run(ScanWindow window, PrintStream out, PrintStream err) {
        KeywordConfig config;
        try {
            config = KeywordConfig.load(keywordFile);
        } catch (IOException failure) {
            err.println("双源预览配置失败：" + failure.getMessage());
            return 1;
        }
        var keywords = config.filter().keywords();
        out.println("Research Radar V0.4.10.1 | 双源只读预览 | 各取首页，最多各 25 条");
        out.println("UTC 闭区间：" + window.start() + " 至 " + window.end());
        out.println("关键词配置来源：" + config.source());
        out.println("启用关键词：" + String.join("、", keywords));
        var pages = new ArrayList<SourcePage>();
        for (DatasetSource source : List.of(first, second)) {
            try {
                SourcePage page = source.fetchFirstPage(keywords, window);
                pages.add(page);
                out.println("\n" + source.channel().label + " 查询成功（" + source.channel().createdEvent + "）");
                printPage(page, config.filter(), out);
            } catch (IOException failure) {
                err.println(source.channel().label + " 查询失败：" + failure.getMessage());
            }
        }
        if (pages.size() != 2) {
            out.println("首页 DOI 对照不可用：需要两个成功响应。");
            return 1;
        }
        printOverlap(pages.getFirst(), pages.getLast(), out);
        return 0;
    }

    /** 在每一条候选自己的各段标题与描述上求命中原因，以记录为计数单位。
     * @param page 单个来源的成功页
     * @param filter 由同一份配置构造的筛选器
     * @param out 控制台输出 */
    private static void printPage(SourcePage page, DatasetFilter filter, PrintStream out) {
        out.println("平台候选总数：" + (page.exact() ? "" : "至少 ") + page.total());
        out.printf("首页实收 %d，有效 %d，跳过 %d%n", page.received(), page.candidates().size(), page.skipped().size());
        page.skipped().forEach(out::println);
        out.println("下一页信号：" + (page.hasNext() ? "有" : "无"));
        int matches = 0;
        int missing = 0;
        for (var row : page.candidates()) {
            List<String> reasons = filter.matchingKeywords(row.titles(), row.descriptions());
            if (!reasons.isEmpty()) {
                matches++;
            }
            if (row.doi().isEmpty()) {
                missing++;
            }
            out.printf("  [%s] %s | DOI %s | 命中 %s%n", row.recordId(), String.join(" / ", row.titles()),
                    row.doi().isEmpty() ? "未提供" : row.doi(), reasons.isEmpty() ? "无" : String.join("、", reasons));
            var date = row.publication();
            if (date != null) {
                out.printf("    出版 %s（%s，%s）%n", date.raw(), date.field(), date.precision().label);
            }
        }
        out.printf("有效记录中关键词命中 %d，缺 DOI %d%n", matches, missing);
    }

    /** 两页最多 25×25 对，逐对比较即可保留一对多证据。计数单位为记录对。
     * @param first 第一来源的全部有效候选
     * @param second 第二来源的全部有效候选
     * @param out 显示双方来源、平台 ID 和 DOI 拼写 */
    private static void printOverlap(SourcePage first, SourcePage second, PrintStream out) {
        int pairs = 0;
        for (var left : first.candidates()) {
            for (var right : second.candidates()) {
                if (DoiIdentity.same(left.doi(), right.doi())) {
                    pairs++;
                    out.printf("  %s[%s] %s = %s[%s] %s%n", left.channel().label, left.recordId(), left.doi(),
                            right.channel().label, right.recordId(), right.doi());
                }
            }
        }
        out.println("两张首页中 DOI 相同的有效记录对数：" + pairs);
    }
}
