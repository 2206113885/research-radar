/* 时间模块：不可变 UTC 查询区间。真实运行时间由任务和运行事件各自记录。 */
package researchradar;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/**
 * 平台查询和本地复核共享同一个闭区间，边界统一截到毫秒。
 * @param start 包含在内的 UTC 起点
 * @param end 包含在内的 UTC 终点
 */
record ScanWindow(Instant start, Instant end) {
    /** 原有入口继续采用精确回溯 168 小时。 */
    static final Duration LENGTH = Duration.ofDays(7);
    /** 控制台与 CLI 的单次历史扫描上限。 */
    static final Duration MAX_LENGTH = Duration.ofDays(90);

    /** 先检查原始顺序，再归一精度，避免反向时间被截成同一毫秒。 */
    ScanWindow {
        if (!start.isBefore(end)) throw new IllegalArgumentException("开始时间必须早于结束时间");
        start = start.truncatedTo(ChronoUnit.MILLIS);
        end = end.truncatedTo(ChronoUnit.MILLIS);
        if (!start.isBefore(end)) throw new IllegalArgumentException("窗口至少需要相隔一毫秒");
    }

    /** @param end 兼容命令的固定 UTC 截止点 */
    ScanWindow(Instant end) { this(end.minus(LENGTH), end); }

    /** 预设按固定时长回溯，与日历日和夏令时无关。 */
    static ScanWindow recent(Instant now, int days) {
        if (days != 1 && days != 7 && days != 30) throw new IllegalArgumentException("预设仅接受 1、7 或 30 天");
        return new ScanWindow(now.minus(Duration.ofDays(days)), now);
    }

    /** 按当地日历取首日的第一个有效时刻与末日最后一毫秒，跨夏令时时一天可为 23 或 25 小时。 */
    static ScanWindow dates(LocalDate first, LocalDate last, ZoneId zone) {
        if (last.isBefore(first)) throw new IllegalArgumentException("开始日期必须早于或等于结束日期");
        var localStart = first.atStartOfDay(zone);
        var localEnd = last.atStartOfDay(zone);
        if (!localStart.toLocalDate().equals(first) || !localEnd.toLocalDate().equals(last))
            throw new IllegalArgumentException("所选时区中不存在该起止日期");
        return new ScanWindow(localStart.toInstant(), last.plusDays(1).atStartOfDay(zone).toInstant().minusMillis(1));
    }

    /** @return 已核对的有限历史窗口；未来终点与超过 90 个 24 小时的范围会拒绝。 */
    ScanWindow validate(Instant now) {
        if (end.isAfter(now)) throw new IllegalArgumentException("结束时间不能在未来，扫描当天可选择预设或明确 UTC 时刻");
        if (Duration.between(start, end).compareTo(MAX_LENGTH) > 0)
            throw new IllegalArgumentException("单次最多 90×24 小时，请将历史区间分段");
        return this;
    }

    /** @param time 平台字段按其偏移量转换后的时刻 @return 是否落在该闭区间 */
    boolean contains(Instant time) { return !time.isBefore(start) && !time.isAfter(end); }
}
