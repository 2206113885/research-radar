/*
 * 扫描命令模块：Main 注入客户端和本地历史，命令取得分页批次并组合筛选器和存储完成一次扫描。
 */
package researchradar;

import java.io.IOException;
import java.io.PrintStream;
import java.util.List;
import researchradar.filter.DatasetFilter;
import researchradar.model.Dataset;
import researchradar.store.DatasetStore;

/** 负责一次扫描的执行顺序和用户报告。每个协作对象各自负责传输、映射、相关性或安全保存。 */
final class ZenodoScanCommand {
    /** 发送带创建时间窗口的 GET，并在返回正文前检查状态。 */
    private final ZenodoClient client;
    /** 绑定调用者指定的历史路径；首次文件操作发生在解析和筛选之后。 */
    private final DatasetStore store;

    /** 绑定扫描使用的真实组件。离线测试传入本机 HTTP 端点和临时文件。
     * @param client 负责从已配置端点逐页取数的客户端
     * @param store 合并本批命中记录的历史存储 */
    ZenodoScanCommand(ZenodoClient client, DatasetStore store) {
        this.client = client;
        this.store = store;
    }

    /**
     * 在预算内收齐分页结果，再统一筛选并合并一次。只在原子替换成功后打印确认的新增记录。
     * @param window 由入口在启动时确定的七天 UTC 窗口
     * @param out 成功报告的输出流
     * @param err 失败诊断的输出流
     * @return 扫描并保存成功为 0，网络、整页解析或存储失败为 1
     */
    int run(ZenodoScanWindow window, PrintStream out, PrintStream err) {
        try {
            ZenodoScanBatch batch = ZenodoScanBatch.collect(client, window);
            List<Dataset> candidates = batch.datasets();
            List<Dataset> matches = new DatasetFilter(ZenodoClient.KEYWORD).filter(candidates);
            // 由存储在同一把锁内判重和写入，避免先读历史估算新增、随后被另一个写入者抢先保存。
            DatasetStore.SaveResult saved = store.mergeAndSave(matches);

            out.println("Research Radar V0.1.1 | Zenodo 扫描报告");
            out.println("记录创建时间（UTC，含两端）：" + window.start() + " 至 " + window.end());
            out.println("查询短语：" + ZenodoClient.KEYWORD + "（每页 " + ZenodoClient.SCAN_PAGE_SIZE
                    + " 条，最多 " + ZenodoScanBatch.MAX_PAGES + " 页）");
            batch.printSummary(out);
            out.println("筛选命中数：" + matches.size());
            out.println("筛选排除数：" + (candidates.size() - matches.size()));
            out.println("新增数量：" + saved.added());
            out.println("重复数量：" + saved.duplicates());
            out.println("保存后的历史总数：" + saved.total());
            if (saved.newDatasets().isEmpty()) {
                out.println("本次没有新发现。");
            } else {
                out.println("本次新发现：");
                for (Dataset dataset : saved.newDatasets()) {
                    out.println(Main.formatDataset(dataset));
                }
            }
            return 0;
        } catch (IOException failure) {
            err.println("Zenodo 扫描失败（UTC " + window.start() + " 至 " + window.end() + "）：" + failure.getMessage());
            return 1;
        }
    }
}
