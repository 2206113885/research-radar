/* 资源列表 HTTP 会话。每轮独立计时，只有固定端点可以收到本来源的授权头。 */
package researchradar;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.concurrent.*;
import java.util.regex.Pattern;

/** 对所有页和一次限速重试共享总预算，重定向及失败正文都不会被用作请求目标。 */
final class ResourceHttp implements AutoCloseable {
    /** 生产会话总时限 180 秒，每次从发起 GET 到正文完成最多 20 秒。 */
    private final long deadline;
    /** 单页限时含响应正文，也受本来源剩余时间约束。 */
    private final Duration requestTimeout;
    /** 同一来源复用连接池，响应体订阅器限制分块和定长响应。 */
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    /** 生产收件方与授权头一一对应，令牌仅参与创建单个请求。 */
    private final ResourceSource source;
    private final URI endpoint;
    private final String token;
    private final Duration interval;
    /** 下次允许开始的单调时钟值，以及整轮可用的一次显式限速重试。 */
    private long next = System.nanoTime();
    private boolean retried;

    /** 测试使用随机回环端口与合成凭据；生产构造由 ResourceScanner 固定地址。 */
    ResourceHttp(ResourceSource source, URI endpoint, String token, Duration interval) {
        this(source,endpoint,token,interval,Duration.ofSeconds(20),Duration.ofSeconds(180));
    }

    /** 短时限仅供随机回环测试复现响应头和正文超时，正式入口使用上面的固定预算。 */
    ResourceHttp(ResourceSource source, URI endpoint, String token, Duration interval,
                 Duration requestTimeout, Duration sourceTimeout) {
        deadline = System.nanoTime() + sourceTimeout.toNanos();
        this.requestTimeout = requestTimeout;
        this.source = source;
        this.endpoint = endpoint;
        this.token = token;
        this.interval = interval;
    }

    /** 构造本地参数串。记录 URL 和 HTTP 状态，绝不保存授权头及服务端错误正文。 */
    HttpResponse<String> get(String parameters, ResourceScanner.Run run) throws IOException, InterruptedException {
        URI target = URI.create(endpoint + "?" + parameters);
        while (true) {
            long wait = next - System.nanoTime();
            if (next >= deadline || System.nanoTime() >= deadline) throw new IOException("等待超过来源总时间预算");
            if (wait > 0) TimeUnit.NANOSECONDS.sleep(wait);
            long remaining = Math.min(requestTimeout.toNanos(), deadline - System.nanoTime());
            if (remaining <= 0) throw new IOException("来源时间预算已耗尽");
            var request = HttpRequest.newBuilder(target).timeout(Duration.ofNanos(remaining))
                    .header("User-Agent", MetadataHttpClient.USER_AGENT)
                    .header("Accept", source == ResourceSource.HF_DATASET ? "application/json" : "application/vnd.github+json");
            if (source == ResourceSource.GITHUB_REPOSITORY) request.header("X-GitHub-Api-Version", "2022-11-28");
            if (token != null && !token.isBlank()) request.header("Authorization", "Bearer " + token);
            run.requests.add(target.getRawQuery());
            var pending = client.sendAsync(request.build(), info -> new LimitedTextBody());
            HttpResponse<String> response;
            try { response = pending.get(remaining, TimeUnit.NANOSECONDS); }
            catch (TimeoutException failure) { throw new IOException("等待完整响应超时"); }
            catch (ExecutionException failure) {
                Throwable cause = failure.getCause();
                if (cause instanceof HttpTimeoutException) throw new IOException("等待完整响应超时");
                if (cause instanceof IOException && "HTTP 正文超过 4 MiB".equals(cause.getMessage()))
                    throw new IOException("HTTP 正文超过 4 MiB");
                throw new IOException("网络连接或正文传输失败");
            }
            finally { pending.cancel(true); }
            next = System.nanoTime() + interval.toNanos();
            int code = response.statusCode();
            var headers = response.headers();
            long seconds = rateWait(headers);
            run.statuses.add("HTTP " + code + (seconds >= 0 ? " · 限速等待 " + seconds + " 秒" : ""));
            if (seconds >= 0) {
                if (seconds > 180) next = deadline;
                else next = Math.max(next, System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds));
            }
            if (code == 200) {
                String media = headers.firstValue("Content-Type").orElse("").split(";",2)[0].strip();
                if (!media.equalsIgnoreCase("application/json") && !media.equalsIgnoreCase("application/vnd.github+json"))
                    throw new IOException("列表响应媒体类型无效");
                return response;
            }
            if ((code == 429 || code == 403) && seconds >= 0 && !retried) {
                retried = true;
                continue;
            }
            throw new IOException("HTTP " + code + ((code == 429 || code == 403) ? " · 限速或拒绝访问，已停止" : ""));
        }
    }

    /** Retry-After 支持秒和 HTTP 日期。GitHub 主配额及 Hub 窗口使用各自响应头。 */
    private long rateWait(HttpHeaders headers) throws IOException {
        long delay = -1;
        try {
            var retry = headers.firstValue("Retry-After");
            if (retry.isPresent()) {
                String raw = retry.get();
                delay = raw.matches("[0-9]+") ? Long.parseLong(raw) : secondsUntil(
                        ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
            }
            if (source == ResourceSource.GITHUB_REPOSITORY && headers.firstValue("X-RateLimit-Remaining").orElse("").equals("0")) {
                var reset = headers.firstValue("X-RateLimit-Reset");
                if (reset.isEmpty()) return 181;
                delay = Math.max(delay, secondsUntil(Instant.ofEpochSecond(Long.parseLong(reset.get()))));
            }
            if (source == ResourceSource.HF_DATASET) {
                for (String group : headers.allValues("RateLimit")) {
                    for (String policy : group.split(",")) {
                        if (!Pattern.compile("(?:^|;)\\s*r=0(?:;|$)").matcher(policy).find()) continue;
                        var reset = Pattern.compile("(?:^|;)\\s*t=(\\d+)").matcher(policy);
                        delay = Math.max(delay, reset.find() ? Long.parseLong(reset.group(1)) : 181);
                    }
                }
            }
            return delay;
        } catch (RuntimeException invalid) { throw new IOException("限速响应头无效"); }
    }

    /** 向上取整，避免在服务器声明的恢复时刻之前恢复请求。 */
    private static long secondsUntil(Instant when) {
        return Math.max(0, Duration.between(Instant.now(), when).getSeconds() + 1);
    }

    /** 只取 next 链接的正向页号或不透明 cursor；原查询和全部展开字段由本地重建。 */
    String next(HttpHeaders headers, ResourceSource.Query query, int page) throws IOException {
        String result = null;
        for (String header : headers.allValues("Link")) {
            for (String part : header.split(",(?=\\s*<)")) {
                if (!Pattern.compile("(?i);\\s*rel=\"?next\"?(?:;|\\s*$)").matcher(part).find()) continue;
                var match = Pattern.compile("^\\s*<([^>]+)>").matcher(part);
                if (!match.find() || result != null) throw new IOException("分页 Link 不唯一或格式无效");
                try {
                    URI uri = URI.create(match.group(1));
                    if (!endpoint.getScheme().equals(uri.getScheme()) || !endpoint.getRawAuthority().equals(uri.getRawAuthority())
                            || !endpoint.getRawPath().equals(uri.getRawPath()) || uri.getRawFragment() != null
                            || uri.getRawQuery() == null) throw new IOException("分页地址越出固定端点");
                    var values = new HashMap<String,String>();
                    for (String pair : uri.getRawQuery().split("&")) {
                        var parts = pair.split("=", 2);
                        if (parts.length == 2 && (parts[0].equals("page") || parts[0].equals("cursor"))
                                && values.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8)) != null)
                            throw new IOException("分页参数重复");
                    }
                    if (source == ResourceSource.GITHUB_REPOSITORY) {
                        if (!String.valueOf(page + 1).equals(values.get("page"))) throw new IOException("分页页号漂移");
                        result = query.parameters().replace("&page=1", "&page=" + (page + 1));
                    } else {
                        String cursor = values.get("cursor");
                        if (cursor == null || cursor.isBlank() || cursor.length() > 4096) throw new IOException("分页游标无效");
                        result = query.parameters() + "&cursor=" + MetadataHttpClient.encodeParameter(cursor);
                    }
                } catch (IllegalArgumentException invalid) { throw new IOException("分页链接无效"); }
            }
        }
        return result;
    }

    /** 清理任务专属连接池。 */
    @Override public void close() { client.close(); }
}
