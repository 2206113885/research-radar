/*
 * 扫描命令模块：Main 注入客户端和本地历史，命令取得分页批次并组合筛选器和存储完成一次扫描。
 */
package researchradar;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import researchradar.filter.DatasetFilter.Match;
import researchradar.model.Dataset;
import researchradar.store.DatasetStore;

/** 负责一次扫描的执行顺序和用户报告。每个协作对象各自负责传输、映射、相关性或安全保存。 */
final class ZenodoScanCommand {
    /** 发送带创建时间窗口的 GET，并在返回正文前检查状态。 */
    private final ZenodoClient client;
    /** 绑定调用者指定的历史路径；首次文件操作发生在解析和筛选之后。 */
    private final DatasetStore store;
    /** 工作目录下可选的自定义词表路径，每次启动扫描时读取一次。 */
    private final Path keywordFile;

    /** 绑定扫描使用的真实组件。离线测试传入本机 HTTP 端点和临时文件。
     * @param client 负责从已配置端点逐页取数的客户端
     * @param store 合并本批命中记录的历史存储
     * @param keywordFile 自定义词表位置，不存在时读取类路径中的词表 */
    ZenodoScanCommand(ZenodoClient client, DatasetStore store, Path keywordFile) {
        this.client = client;
        this.store = store;
        this.keywordFile = keywordFile;
    }

    /**
     * 在预算内收齐分页结果，再统一筛选并合并一次。只在原子替换成功后打印确认的新增记录。
     * @param window 由入口在启动时确定的七天 UTC 窗口
     * @param out 成功报告的输出流
     * @param err 失败诊断的输出流
     * @return 扫描并保存成功为 0，配置、网络、整页解析或存储失败为 1
     */
    int run(ZenodoScanWindow window, PrintStream out, PrintStream err) {
        try {
            KeywordConfig config = KeywordConfig.load(keywordFile);
            List<String> keywords = config.filter().keywords();
            ZenodoScanBatch batch = ZenodoScanBatch.collect(client, window, keywords);
            List<Dataset> candidates = batch.datasets();
            List<Match> matches = config.filter().findMatches(candidates);
            // 由存储在同一把锁内判重和写入，避免先读历史估算新增、随后被另一个写入者抢先保存。
            DatasetStore.SaveResult saved = store.mergeAndSave(matches.stream().map(Match::dataset).toList());

            out.println("Research Radar V0.1.3 | Zenodo 扫描报告");
            out.println("记录创建时间（UTC，含两端）：" + window.start() + " 至 " + window.end());
            out.println("关键词配置来源：" + config.source());
            out.println("启用关键词（" + keywords.size() + " 个）：" + String.join("、", keywords));
            out.println("请求预算：每页 " + ZenodoClient.SCAN_PAGE_SIZE + " 条，最多 " + ZenodoScanBatch.MAX_PAGES + " 页");
            batch.printSummary(out);
            out.println("筛选命中数：" + matches.size());
            // 这一子集说明有多少次有效输入凭标题入选；同一身份是否新增由锁内保存结果决定。
            out.println("筛选命中且缺少描述的记录数："
                    + matches.stream().filter(match -> !match.dataset().hasDescription()).count());
            out.println("筛选排除数：" + (candidates.size() - matches.size()));
            printKeywordCounts(out, keywords, matches);
            out.println("新增数量：" + saved.added());
            out.println("重复数量：" + saved.duplicates());
            out.println("保存后的历史总数：" + saved.total());
            if (saved.newDatasets().isEmpty()) {
                out.println("本次没有新发现。");
            } else {
                out.println("本次新发现：");
                for (Dataset dataset : saved.newDatasets()) {
                    out.println(Main.formatDataset(dataset));
                    // 对锁内实际新增的首次内容给出原因，后来同 ID 的其他标题不会改变这条说明。
                    out.println("命中关键词：" + String.join("、", config.filter().matchingKeywords(dataset)));
                }
            }
            return 0;
        } catch (IOException failure) {
            err.println("Zenodo 扫描失败（UTC " + window.start() + " 至 " + window.end() + "）：" + failure.getMessage());
            return 1;
        }
    }

    /**
     * 统计每个词在有效记录中命中过的不同 Zenodo ID。跨页重现只在同一个集合里计一次，
     * 同一 ID 可以进入几个词的集合。总命中身份数使用单独的并集。
     * @param out 保存成功后的报告输出流
     * @param keywords 启用词表，包括本次零命中的词
     * @param matches 本批已通过字段校验和字面筛选的记录及其原因
     */
    private static void printKeywordCounts(PrintStream out, List<String> keywords, List<Match> matches) {
        Map<String, Set<String>> idsByKeyword = new LinkedHashMap<>();
        for (String keyword : keywords) {
            idsByKeyword.put(keyword, new HashSet<>());
        }
        Set<String> matchedIds = new HashSet<>();
        for (Match match : matches) {
            String id = match.dataset().getId();
            matchedIds.add(id);
            for (String keyword : match.keywords()) {
                idsByKeyword.get(keyword).add(id);
            }
        }
        out.println("筛选命中的不同候选 ID 数：" + matchedIds.size());
        out.println("逐词命中的有效候选数（每词按 ID 去重，同一候选可命中多个词）：");
        idsByKeyword.forEach((keyword, ids) -> out.println("  " + keyword + "：" + ids.size()));
    }
}
