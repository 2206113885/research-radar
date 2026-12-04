/* 多页预览网络层：在同一来源的所有 GET 之间共享截止时间和额外尝试额度。 */
package researchradar;

import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.Locale;
import java.util.function.LongSupplier;

/** 一个对象代表一个来源的一次连续采集，只在请求成功后交付一个完整响应。 */
final class RequestBudget {
    /** 每来源共用三个额外 GET，每页至多使用其中一个。 */
    static final int EXTRA_ATTEMPTS = 3;
    /** 同一逻辑页最多使用一次重试。配置 API 读取实际循环的边界值。 */
    static final int RETRIES_PER_PAGE = 1;
    /** 来源的网络、退避与页间处理共享这个时限。 */
    static final Duration SOURCE_LIMIT = Duration.ofMinutes(3);
    /** 单次允许等待的最长退避；超出时放弃该来源。 */
    private static final Duration MAX_DELAY = Duration.ofSeconds(10);
    /** 等待动作可在测试中替换成推进单调时间或抛出中断。 */
    interface Sleeper {
        /** @param delay 应等待的时长
         * @throws InterruptedException 收到取消信号 */
        void sleep(Duration delay) throws InterruptedException;
    }

    /** 只公布可稳定分类的诊断，避免平台正文、路径和驱动细节泄漏。 */
    static String publicFailure(String message) {
        var state = java.util.regex.Pattern.compile("返回 HTTP ([1-5][0-9][0-9])，查询失败").matcher(message);
        if (state.find()) return "平台返回 HTTP " + state.group(1);
        if (message.contains("超时") || message.contains("时限")) return "采集等待超时或总时限已耗尽";
        if (message.contains("中断")) return "采集已中断";
        if (message.contains("重放") || message.contains("重复页面")) return "分页证据重复";
        return "来源采集失败";
    }

    /** 已发起的应用层 GET 尝试，含第一次及重试。 */
    private int attempts;
    /** 已经实际发起的额外尝试。 */
    private int retries;
    /** 单调计时的起点与总预算，纳秒差值不受系统日期校准影响。 */
    private final long start;
    private final Duration limit;
    /** 注入的计时器、HTTP 日期用 UTC 时钟及可中断等待。 */
    private final LongSupplier nanos;
    private final Clock wall;
    private final Sleeper sleeper;
    /** 输出每次退避的原因、页号和毫秒数。 */
    private final PrintStream out;
    /** 仅统一账本使用的请求参数记录，未启用时保持为空。 */
    private java.util.List<String> consoleRequests;

    /** @param out 本次来源报告的输出流 */
    RequestBudget(PrintStream out) {
        this(SOURCE_LIMIT, System::nanoTime, Clock.systemUTC(), Thread::sleep, out);
    }

    /** 带统一账本审计的预算；构造和限速规则与原入口相同。 */
    RequestBudget(PrintStream out, java.util.List<String> requests) {
        this(out);
        consoleRequests = requests;
    }

    /** @param limit 来源总时限
     * @param nanos 单调纳秒计时器
     * @param wall 解释绝对 HTTP 日期的时钟
     * @param sleeper 可中断的退避动作
     * @param out 报告输出流 */
    RequestBudget(Duration limit, LongSupplier nanos, Clock wall, Sleeper sleeper, PrintStream out) {
        this.limit = limit;
        this.nanos = nanos;
        this.wall = wall;
        this.sleeper = sleeper;
        this.out = out;
        start = nanos.getAsLong();
    }

    /** 连续调用同一 URI，调用者只会得到一个响应，JSON 映射与候选追加都在外层进行。
     * @param http 保留原有单次超时的传输客户端
     * @param uri 已组装的可信地址及固定查询
     * @param accept 平台的媒体类型
     * @return 首次或重试成功取得的响应
     * @throws IOException 永久错误、预算耗尽、第二次暂时故障或中断 */
    HttpResponse<String> get(MetadataHttpClient http, URI uri, String accept) throws IOException {
        return get(http, uri, accept, () -> {});
    }

    /** 每次实际 GET（包含重试）之前执行来源专用限速，再重新核对剩余预算。 */
    interface BeforeAttempt {
        void await() throws IOException;
    }

    /** 与普通分页共享截止时间、Retry-After 与重试计数。 */
    HttpResponse<String> get(MetadataHttpClient http, URI uri, String accept, BeforeAttempt pace) throws IOException {
        for (int retry = 0; ; retry++) {
            // 首次 GET 与重试都先核实时限，仅在即将发送时消耗额度。
            remaining();
            pace.await();
            var left = remaining();
            if (retry > 0) retries++;
            attempts++;
            if (consoleRequests != null) consoleRequests.add(uri.getRawQuery());
            try {
                return http.get(uri, accept, left);
            } catch (TransientGetFailure failure) {
                if (retry >= RETRIES_PER_PAGE)
                    throw new IOException(failure.getMessage() + "，本页重试已用完", failure);
                if (retries >= EXTRA_ATTEMPTS)
                    throw new IOException(failure.getMessage() + "，来源重试预算已耗尽", failure);
                backoff(failure);
            }
        }
    }

    /** @param failure 本页暂时故障及 Retry-After 提示
     * @throws IOException 剩余额度不足以等待，或等待被中断 */
    private void backoff(TransientGetFailure failure) throws IOException {
        var minimum = retryDelay(failure.retryAfter, wall.instant());
        var backoff = Duration.ofMillis(500L << retries);
        var delay = minimum.compareTo(backoff) > 0 ? minimum : backoff;
        if (delay.compareTo(MAX_DELAY) > 0 || delay.compareTo(remaining()) >= 0) {
            throw new IOException(failure.getMessage() + "，等待要求超过预算（Retry-After="
                    + failure.retryAfter + "）", failure);
        }
        out.printf("第 %d 页首次尝试失败：%s；退避 %d ms 后重试同一 GET%n",
                pages(), failure.getMessage(), delay.toMillis());
        try {
            sleeper.sleep(delay);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("重试等待被中断", interrupted);
        }
    }

    /** @return 已发起至少一次 GET 的逻辑页数 */
    int pages() {
        return attempts - retries;
    }

    /** @return 含重试在内的实际 GET 次数 */
    int attempts() { return attempts; }

    /** @return 已实际发出的额外 GET 数 */
    int retries() { return retries; }

    /** @return 中断或超时之前仍可用于本次请求的时间
     * @throws IOException 已达到来源截止时间或线程要求停止 */
    Duration remaining() throws IOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new IOException("线程已中断，停止采集");
        }
        var left = limit.minusNanos(nanos.getAsLong() - start);
        if (!left.isPositive()) {
            throw new IOException("来源总耗时预算已到期");
        }
        return left;
    }

    /** 无论成功或失败，三个请求计数和耗时均来自同一组实际调用。 */
    void print() {
        out.printf("逻辑请求页数 %d，应用层尝试 %d，重试 %d，来源耗时 %d ms%n",
                pages(), attempts, retries, Duration.ofNanos(nanos.getAsLong() - start).toMillis());
    }

    /** 解析 delta-seconds 或 HTTP-date（含两种旧格式）。非法头使用本地退避，极大秒数饱和为超预算。
     * @param header Retry-After 原值
     * @param now 当前 UTC 时刻，与数据查询窗口无关
     * @return 服务端要求的最短非负等待时间 */
    static Duration retryDelay(String header, Instant now) {
        String raw = header.strip();
        if (raw.matches("[0-9]+")) {
            try {
                return Duration.ofSeconds(Long.parseLong(raw));
            } catch (NumberFormatException overflow) {
                return MAX_DELAY.plusSeconds(1);
            }
        }
        if (raw.isEmpty()) {
            return Duration.ZERO;
        }
        try {
            LocalDateTime date;
            if (raw.contains("-")) {
                // 双位年份落入含当前年份的百年区间，未来最多 50 年。
                int comma = raw.indexOf(", ");
                if (comma < 0) {
                    return Duration.ZERO;
                }
                var parser = new DateTimeFormatterBuilder().appendPattern("dd-MMM-")
                        .appendValueReduced(ChronoField.YEAR, 2, 2, now.atZone(ZoneOffset.UTC).getYear() - 49)
                        .appendPattern(" HH:mm:ss 'GMT'").toFormatter(Locale.US).withResolverStyle(ResolverStyle.STRICT);
                date = LocalDateTime.parse(raw.substring(comma + 2), parser);
                if (date.isAfter(LocalDateTime.ofInstant(now, ZoneOffset.UTC).plusYears(50))) {
                    date = date.minusYears(100);
                }
                if (!date.format(DateTimeFormatter.ofPattern("EEEE", Locale.US)).equals(raw.substring(0, comma))) {
                    return Duration.ZERO;
                }
            } else if (raw.contains(",")) {
                date = LocalDateTime.parse(raw, DateTimeFormatter.ofPattern("EEE, dd MMM uuuu HH:mm:ss 'GMT'", Locale.US)
                        .withResolverStyle(ResolverStyle.STRICT));
            } else {
                date = LocalDateTime.parse(raw.replace("  ", " "),
                        DateTimeFormatter.ofPattern("EEE MMM d HH:mm:ss uuuu", Locale.US).withResolverStyle(ResolverStyle.STRICT));
            }
            Duration delay = Duration.between(now, date.toInstant(ZoneOffset.UTC));
            return delay.isNegative() ? Duration.ZERO : delay;
        } catch (DateTimeParseException invalid) {
            return Duration.ZERO;
        }
    }
}
