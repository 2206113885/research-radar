/*
 * Zenodo 近期查询的时间规则。客户端、解析器和报告共享一次扫描确定的同一个窗口。
 */
package researchradar;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * 表示截至扫描启动时的 168 小时。Instant 定位 UTC 时间轴上的一点，跨月份和夏令时也能按时长计算。
 * @param end 本次查询的截止时间，两端都包括在内
 */
record ZenodoScanWindow(Instant end) {
    /** 固定到毫秒精度，使报告和查询发送完全相同的边界。
     * @param end 扫描启动时读取一次的时刻 */
    ZenodoScanWindow {
        end = end.truncatedTo(ChronoUnit.MILLIS);
    }

    /** @return 从截止时间精确回溯七个 24 小时得到的起点 */
    Instant start() {
        return end.minus(Duration.ofDays(7));
    }

    /** 检查响应中的创建时间，边界值也属于本次扫描。
     * @param created 已按响应的偏移量转换到 UTC 的时间点
     * @return 该时间点位于闭区间内时为真 */
    boolean contains(Instant created) {
        return !created.isBefore(start()) && !created.isAfter(end);
    }
}
