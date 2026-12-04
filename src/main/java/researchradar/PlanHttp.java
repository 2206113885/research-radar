/* OAuth、模型目录与 Responses 的有界 HTTP 传输。调用者提供固定端点，错误只携带应用定义的诊断。 */
package researchradar;

import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

/** 对整个交换设置截止时间，包含服务器发来响应头后迟迟未结束的正文。 */
final class PlanHttp implements AutoCloseable {
    /** 请求按完整 UTF-8 JSON 计量，响应按流上的实际字节计量。 */
    static final int INPUT_BYTES=400_000, RESPONSE_BYTES=2_000_000;

    /** 云端策略到达本方法前已固定端点、模型及凭据。这里只发送一次，并记录推理尝试。 */
    LlmProvider.Output infer(HttpRequest.Builder request,ProviderId provider) throws IOException {
        try {
            return read(request,120,RESPONSE_BYTES,provider,stream->ResponsesStream.stream(stream,provider));
        } catch(Failure failure) {
            failure.inferenceAttempted=true;
            throw failure;
        }
    }

    static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NEVER).version(HttpClient.Version.HTTP_1_1).build();
    /** 本地请求强制直连，不继承 JVM 或系统代理。 */
    private final HttpClient direct = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .proxy(HttpClient.Builder.NO_PROXY).followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1).build();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    /** 生产传输只使用原请求；测试装配可将固定官方请求交给随机回环服务。 */
    private final java.util.function.BiFunction<ProviderId,HttpRequest,HttpRequest> transport;
    PlanHttp() { this((provider,call)->call); }
    PlanHttp(java.util.function.BiFunction<ProviderId,HttpRequest,HttpRequest> transport) { this.transport=transport; }

    /** 只把固定错误类别交给工作台，令牌响应或供应商错误正文从不进入诊断。 */
    static final class Failure extends IOException {
        private static final long serialVersionUID = 1L;
        /** 推理 POST 已进入传输层时才计数，刷新与输入超限均不计入。 */
        boolean inferenceAttempted;
        /** 保存实际 HTTP 拒绝码，供密钥适配器清除过期验证状态。 */
        int httpStatus;
        /** 流内失败也可能有实际模型与计数，只有服务器提供的值才会随任务返回。 */
        String terminalEvent;
        transient LlmProvider.Output observation;
        Failure(String reason) { super(reason); }
    }

    /** 每个字段值分别编码一次，避免回调地址或 PKCE 参数改变表单边界。 */
    static String form(Map<String,String> fields) {
        return fields.entrySet().stream().map(e -> encode(e.getKey()) + "=" + encode(e.getValue()))
                .collect(Collectors.joining("&"));
    }
    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }
    static HttpRequest.Builder postForm(URI uri, Map<String,String> fields) {
        return HttpRequest.newBuilder(uri).header("Content-Type","application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(fields)));
    }
    /** 读取 JSON 必填字符串，避免将错误正文、null 或数字转换成凭据。 */
    static String field(JsonNode node, String key) throws Failure {
        var value = node.path(key);
        if (!value.isTextual() || value.textValue().isBlank()) throw new Failure("服务数据格式错误");
        return value.textValue();
    }
    @FunctionalInterface interface Reader<T> { T read(InputStream stream) throws IOException; }
    /** 小型响应也使用与 SSE 相同的字节预算及超时处理。 */
    JsonNode json(HttpRequest.Builder request) throws IOException {
        return read(request, 20, 2_000_000, stream -> JSON.readTree(stream));
    }
    /** 每次调用只发送一次；计时器关闭流以唤醒已取得响应头的读者。 */
    <T> T read(HttpRequest.Builder request, int seconds, int limit, Reader<T> reader) throws IOException {
        return read(request,seconds,limit,ProviderId.CHATGPT,reader);
    }
    /** 同一传输预算也覆盖密钥目录与错误正文，厂商身份由调用方随请求固定。 */
    <T> T read(HttpRequest.Builder request,int seconds,int limit,ProviderId provider,Reader<T> reader) throws IOException {
        if(provider.local()) throw new Failure("本地请求需要独立的端点校验");
        var call=request.timeout(Duration.ofSeconds(seconds)).build();
        if(call.headers().firstValue("Authorization").isPresent()) {
            boolean catalog=call.method().equals("GET") && call.uri().equals(provider.endpoint("models"));
            boolean responses=call.method().equals("POST") && call.uri().equals(provider.endpoint("responses"));
            if(!catalog && !responses) throw new Failure("凭据只能发送至已固定的厂商端点");
        }
        return exchange(client,transport.apply(provider,call),seconds,limit,provider,reader);
    }

    /** 本地白名单在直连传输之前核验方法、端口、固定路径和认证归属。测试也走相同边界。 */
    <T> T local(HttpRequest.Builder request,int seconds,LocalEndpoint endpoint,Reader<T> reader) throws IOException {
        var call=request.timeout(Duration.ofSeconds(seconds)).build();
        endpoint.verify(call);
        try {
            return exchange(direct,call,seconds,RESPONSE_BYTES,endpoint.provider(),reader);
        } catch(Failure failure) {
            failure.inferenceAttempted=call.method().equals("POST");
            throw failure;
        }
    }

    /** 全部协议共享字节计数和覆盖正文的截止时间；每次只调用一次 send。 */
    private <T> T exchange(HttpClient channel,HttpRequest call,int seconds,int limit,ProviderId provider,Reader<T> reader) throws IOException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
        try {
            var response = channel.send(call,HttpResponse.BodyHandlers.ofInputStream());
            try (var raw = new BufferedInputStream(response.body())) {
                int status = response.statusCode();
                long remaining = deadline-System.nanoTime();
                if (remaining <= 0) throw new Failure("网络超时");
                var stop = timer.schedule(() -> cancelRead(response.body()),
                        remaining,TimeUnit.NANOSECONDS);
                try {
                    String media=response.headers().firstValue("Content-Type").orElse("");
                    String expected=call.headers().firstValue("Accept").orElse("");
                    boolean inference=expected.equals("text/event-stream") || expected.equals("application/x-ndjson");
                    // 真实会员响应可能省略媒体类型。仅在 HTTP 200 且开头确有 SSE 字段时交给原解析器。
                    // mark/reset 在同一响应中回看前缀；解析器仍须读到完整的成功事件。
                    boolean validStream=!inference || media.split(";",2)[0].strip().equalsIgnoreCase(expected)
                            || status==200 && provider==ProviderId.CHATGPT && media.isBlank() && hasEventPrefix(raw);
                    if (!validStream || status!=200 && (inference || provider!=ProviderId.CHATGPT)) {
                        throw PlanResponseError.http(provider,status,media,response.headers().firstValue("x-request-id").orElse(""),raw);
                    }
                    if (status!=200) throw new Failure(switch(status) {
                        case 401,403 -> "授权失败";
                        case 429 -> "请求受到限流，请稍后手动确认";
                        default -> "服务请求失败（HTTP "+status+"）";
                    });
                    var result = reader.read(new FilterInputStream(raw) {
                        private long used;
                        private int count(int size) throws IOException {
                            if (size > 0 && (used += size) > limit) throw new Failure("响应超过读取预算");
                            return size;
                        }
                        @Override public int read(byte[] b,int off,int len) throws IOException { return count(super.read(b,off,len)); }
                        @Override public int read() throws IOException { int v=super.read(); if(v>=0) count(1); return v; }
                    });
                    if (System.nanoTime() >= deadline) throw new Failure("网络超时");
                    return result;
                } finally { stop.cancel(false); }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new Failure("网络请求中断");
        } catch (Failure controlled) { throw controlled; }
        catch (com.fasterxml.jackson.core.JacksonException malformed) { throw new Failure("服务响应 JSON 格式错误"); }
        catch (IOException error) { throw new Failure(System.nanoTime()>=deadline || error instanceof HttpTimeoutException ? "网络超时" : "网络连接中断或不可达"); }
    }
    /** 最多探读 64 字节，跳过初始空行后检查标准字段，复位以免丢失首个事件。 */
    private static boolean hasEventPrefix(BufferedInputStream raw) throws IOException {
        raw.mark(64);
        try {
            int consumed=0,first;
            do { first=raw.read(); consumed++; }
            while((first=='\r' || first=='\n') && consumed<58);
            if(first!='d' && first!='e') return false;
            String suffix=first=='d'?"ata:":"vent:";
            for(int i=0;i<suffix.length();i++) if(raw.read()!=suffix.charAt(i)) return false;
            return true;
        } finally { raw.reset(); }
    }

    /** 定时器释放底层流，将超时传回持有 try-with-resources 的工作线程。 */
    private static void cancelRead(InputStream stream) {
        try { stream.close(); } catch (IOException ignored) { /* 读取线程将返回失败。 */ }
    }
    @Override public void close() { timer.shutdownNow(); client.shutdownNow(); direct.shutdownNow(); }
}
