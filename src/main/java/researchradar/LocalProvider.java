/* 本地推理策略。目录只读，用户确认后才能发送一份已绑定的输入。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 每个实例固定一个回环目标、协议和可选密钥。进程重启会产生新的配置修订，旧确认随之失效。 */
final class LocalProvider implements LlmProvider.Configured {
    static final int WAIT_SECONDS = 300, OUTPUT_CAP = 2048, UNKNOWN_INPUT_BYTES = 8192;
    private final ProviderId id;
    private final LocalEndpoint endpoint;
    private final PlanHttp http;
    private final String key;
    private final String revision = UUID.randomUUID().toString();
    /** 无效配置只影响此实例，公开诊断不会拼入环境变量原值。 */
    private final String configError;
    private final int timeout;
    private boolean connected;
    private List<Model> catalog = List.of();
    private Model selection;
    private String notice = "";

    LocalProvider(ProviderId id, String address, String key, PlanHttp http) {
        this(id,address,key,http,WAIT_SECONDS);
    }
    /** 包内测试可缩短交换期限。生产上限固定为五分钟。 */
    LocalProvider(ProviderId id,String address,String key,PlanHttp http,int timeout) {
        if (!id.local() || timeout < 1 || timeout > WAIT_SECONDS) throw new IllegalArgumentException("本地服务配置错误");
        this.id=id;
        this.key=id==ProviderId.VLLM && key!=null ? key : "";
        this.http=http;
        this.timeout=timeout;
        LocalEndpoint target=null;
        String error="";
        try { target=LocalEndpoint.parse(id,address); }
        catch (IllegalArgumentException invalid) { error="地址配置无效，请设置规范的 IPv4 回环 HTTP 地址、端口及 /v1/"; }
        if (!this.key.chars().allMatch(c->c>=33 && c<=126)) error="vLLM 密钥配置格式无效";
        endpoint=target;
        configError=error;
    }
    @Override public ProviderId id() { return id; }
    @Override public String revision() { return revision; }
    @Override public String recipient() { return endpoint==null?"无有效连接目标":endpoint.inference().toString(); }
    @Override public synchronized Status status() {
        String choice=selection==null?"":new Choice(id,revision,selection,"",recipient(),id.protocol()).fingerprint();
        return new Status(connected,connected && selection!=null,false,configError.isEmpty()?notice:configError,
                selection==null?"":selection.slug(),false,choice,recipient(),!key.isEmpty());
    }

    /** 方法和地址在传输层再核对一次。只有 vLLM 的专属密钥能进入这个请求头。 */
    private HttpRequest.Builder request(String path,String expected) throws PlanHttp.Failure {
        if (!configError.isEmpty()) throw new PlanHttp.Failure(configError);
        if (!revision.equals(expected)) throw new PlanHttp.Failure("本地连接修订已改变，请重新确认");
        var builder=HttpRequest.newBuilder(endpoint.base().resolve(path));
        if (!key.isEmpty()) builder.header("Authorization","Bearer "+key);
        return builder;
    }
    /** 元数据不加载权重，不触发推理。 */
    private JsonNode metadata(String path,String expected) throws IOException {
        return http.local(request(path,expected).GET(),5,endpoint,PlanHttp.JSON::readTree);
    }

    /** Ollama 从已加载进程读取实际窗口。缺失或不能取得进程列表时保留未知。 */
    private Map<String,Long> runningWindows(String expected) {
        var windows=new HashMap<String,Long>();
        try {
            var result=metadata("/api/ps",expected);
            if (result!=null) for (var model:result.path("models")) {
                Long window=limit(model.path("context_length"));
                if (window!=null) windows.put(model.path("name").asText(),window);
            }
        } catch (IOException unavailable) { /* 可选的运行时资料不影响已验证的目录。 */ }
        return windows;
    }
    private static Long limit(JsonNode field) {
        return field.isIntegralNumber() && field.canConvertToInt() && field.intValue()>0 ? field.longValue() : null;
    }

    /** 最低验明版本支持原生 truncate 与 shift 开关，旧版或无法识别的版本不能安全发送论文。 */
    private void checkOllamaVersion(String expected) throws IOException {
        var result=metadata("/api/version",expected);
        String version=result==null?"":result.path("version").asText();
        var parts=version.split("\\.",-1);
        if (parts.length==3 && version.matches("[0-9]+\\.[0-9]+\\.[0-9]+")) try {
            int major=Integer.parseInt(parts[0]), minor=Integer.parseInt(parts[1]), patch=Integer.parseInt(parts[2]);
            if (major>0 || minor>12 || minor==12 && patch>=6) return;
        } catch (NumberFormatException invalid) { /* 数值越界按未知版本处理。 */ }
        throw new PlanHttp.Failure("需要可核验的 Ollama 0.12.6 或更新稳定版本");
    }

    @Override public synchronized List<Model> models(String expected) throws IOException {
        try {
            if (id==ProviderId.OLLAMA) checkOllamaVersion(expected);
            var data=metadata("models",expected);
            // Ollama 0.40.10 的空目录实测为 {"object":"list","data":null}。
            boolean emptyOllama=id==ProviderId.OLLAMA && data!=null && "list".equals(data.path("object").asText())
                    && data.path("data").isNull();
            if (!emptyOllama && (data==null || !data.path("data").isArray())) throw new PlanHttp.Failure("本地模型目录格式错误");
            var windows=id==ProviderId.OLLAMA && !data.path("data").isEmpty()?runningWindows(expected):Map.<String,Long>of();
            var found=new ArrayList<Model>();
            for (var row:data.path("data")) {
                String slug=PlanHttp.field(row,"id");
                // 已明确标为云模型的条目不能作为本地模型选择；别名、隧道仍需操作者核实。
                if (id==ProviderId.OLLAMA && (slug.endsWith(":cloud") || slug.endsWith("-cloud"))) continue;
                Long window=id==ProviderId.VLLM?limit(row.path("max_model_len")):windows.get(slug);
                found.add(new Model(slug,slug,window,null));
            }
            catalog=List.copyOf(found);
            if (selection!=null) selection=catalog.stream().filter(m->m.slug().equals(selection.slug())).findFirst().orElse(null);
            connected=true;
            notice=catalog.isEmpty()?"服务已连接，目录中没有可选模型":"目录已验证";
            return catalog;
        } catch (IOException failure) {
            connected=false; catalog=List.of(); selection=null; notice=failure.getMessage(); throw failure;
        }
    }
    @Override public synchronized void choose(String expected,Model model) throws IOException {
        if (!connected || !revision.equals(expected) || !catalog.contains(model)) throw new PlanHttp.Failure("请重新获取本地目录");
        selection=model;
    }
    @Override public synchronized Choice selected() throws IOException {
        if (selection==null) throw new PlanHttp.Failure("请先连接本地服务并选择模型");
        return new Choice(id,revision,selection,"",recipient(),id.protocol());
    }

    /** 为输出和聊天模板留空间。按 UTF-8 字节进行保守准入，真正的 Token 边界仍由服务核验。 */
    static int outputCap(Model model) {
        return model.contextWindow()==null ? OUTPUT_CAP : (int)Math.min(OUTPUT_CAP,Math.max(1,model.contextWindow()/3));
    }
    static int inputCap(Model model) {
        return model.contextWindow()==null ? UNKNOWN_INPUT_BYTES :
                (int)Math.max(0,Math.min(PlanHttp.INPUT_BYTES,model.contextWindow()-outputCap(model)-256));
    }
    /** 原样发送整份输入，超预算直接拒绝。两套协议于启动时确定，失败只有一个终态。 */
    @Override public Output infer(Choice choice,String instructions,String input) throws IOException {
        if (choice.provider()!=id || !choice.recipient().equals(recipient()) || !choice.protocol().equals(id.protocol()))
            throw new PlanHttp.Failure("本地连接目标或协议已改变，请重新确认");
        boolean ollama=id==ProviderId.OLLAMA;
        var call=request(ollama?"/api/chat":"responses",choice.revision());
        int inputBytes=instructions.getBytes(StandardCharsets.UTF_8).length+input.getBytes(StandardCharsets.UTF_8).length;
        if (inputBytes>inputCap(choice.target())) throw new PlanHttp.Failure("输入超过本地上下文预算，请选择更小的页码范围");
        int cap=outputCap(choice.target());
        Map<String,Object> fields=ollama?Map.of("model",choice.model(),"stream",true,"truncate",false,"shift",false,
                "messages",List.of(Map.of("role","system","content",instructions),Map.of("role","user","content",input)),
                "options",Map.of("num_predict",cap)):
                Map.of("model",choice.model(),"stream",true,"instructions",instructions,"input",input,
                        "max_output_tokens",cap,"truncation","disabled","store",false);
        byte[] body=PlanHttp.JSON.writeValueAsBytes(fields);
        if (body.length>PlanHttp.INPUT_BYTES) throw new PlanHttp.Failure("序列化请求超过字节上限，请缩小范围");
        call.header("Content-Type","application/json").header("Accept",ollama?"application/x-ndjson":"text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
        var output=http.local(call,timeout,endpoint,ollama?OllamaStream::read:stream->ResponsesStream.stream(stream,id));
        // 某些兼容实现达到输出预算仍报告 completed。无法排除截断时保留用量并拒绝科研成功。
        if (!ollama && output.usage().getOrDefault("output_tokens",0L)>=cap) {
            var failure=new PlanHttp.Failure("本地输出达到上限，请缩小范围");
            failure.inferenceAttempted=true;
            failure.terminalEvent=output.terminal();
            failure.observation=output;
            throw failure;
        }
        return output;
    }
}
