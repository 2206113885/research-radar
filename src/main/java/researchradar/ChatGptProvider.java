/* ChatGPT 套餐目录与 Responses SSE。无工具、无 SDK 重试，输出只接受成功终止事件。 */
package researchradar;

import java.io.*;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 对服务端输出做协议校验；科研证据及 JSON 结构另由分析业务验证。 */
final class ChatGptProvider implements LlmProvider {
    static final int INPUT_BYTES=400_000;
    private final PlanSession sessions;
    private final PlanHttp http;
    private final URI api;
    ChatGptProvider(PlanSession sessions,PlanHttp http,URI api) {
        this.sessions=sessions; this.http=http; this.api=api;
    }
    private HttpRequest.Builder request(String path,String registration) throws IOException {
        String bearer=sessions.access(registration);
        if(bearer.isBlank()) throw new PlanHttp.Failure("授权失败");
        return HttpRequest.newBuilder(api.resolve(path)).header("Authorization","Bearer "+bearer);
    }
    /** 保留账户可见项的服务器顺序；后续选择只接受本目录中的真实 slug。 */
    @Override public List<Model> models(String registration) throws IOException {
        var catalog=http.json(request("models",registration)).path("models");
        if(!catalog.isArray()) throw new PlanHttp.Failure("模型目录格式错误");
        List<Model> models=new ArrayList<>();
        for(var row:catalog) if("list".equals(row.path("visibility").asText()))
            models.add(new Model(PlanHttp.field(row,"slug"),PlanHttp.field(row,"display_name")));
        return List.copyOf(models);
    }
    void select(String registration,String slug) throws IOException {
        if(models(registration).stream().noneMatch(m -> m.slug().equals(slug))) throw new PlanHttp.Failure("模型不可用");
        sessions.select(registration,slug);
    }
    @Override public Choice selected() throws IOException {
        return sessions.selected();
    }
    /** 在序列化后的实际字节上实施预算，超限时由用户重新选择范围。 */
    @Override public Output infer(Choice choice,String instructions,String input) throws IOException {
        byte[] body=PlanHttp.JSON.writeValueAsBytes(Map.of("model",choice.model(),"instructions",instructions,
                "input",List.of(Map.of("role","user","content",input)),"store",false,"stream",true));
        if(body.length>INPUT_BYTES) throw new PlanHttp.Failure("输入超过预算，请选择更小页码范围");
        var call=request("responses",choice.registration()).header("Content-Type","application/json")
                .header("Accept","text/event-stream").POST(HttpRequest.BodyPublishers.ofByteArray(body));
        try { return http.read(call,120,2_000_000,ChatGptProvider::stream); }
        catch(PlanHttp.Failure failure) {
            failure.inferenceAttempted=true;
            throw failure;
        }
    }
    /** 保留供应商返回的非负整数计数，包括 cached_tokens 等分项；缺失的计数保持未知。 */
    private static void collectUsage(com.fasterxml.jackson.databind.JsonNode node,String prefix,Map<String,Long> counts,int depth) {
        if(!node.isObject() || depth>3) return;
        for(var field:node.properties()) {
            if(!field.getKey().matches("[a-z_]{1,60}")) continue;
            String key=prefix+field.getKey();
            var value=field.getValue();
            if(value.isIntegralNumber() && value.canConvertToLong() && value.longValue()>=0) counts.put(key,value.longValue());
            else if(value.isObject()) collectUsage(value,key+".",counts,depth+1);
        }
    }
    /** 完成或失败都只记录服务端实报的模型和计数；失败时舍弃部分输出文本。 */
    private static Output observation(com.fasterxml.jackson.databind.JsonNode response,String text) {
        var usage=new LinkedHashMap<String,Long>();
        collectUsage(response.path("usage"),"",usage,0);
        String model=response.path("model").textValue();
        return new Output(model==null || model.isBlank()?null:model,text,Map.copyOf(usage));
    }

    /** 将终止事件附在受控异常上，使业务失败仍可与缺少终止事件的断流区分。 */
    private static PlanHttp.Failure terminalFailure(String reason,String type,Output output) {
        var failure=new PlanHttp.Failure(reason+"（"+type+"）");
        failure.terminalEvent=type;
        failure.observation=output;
        return failure;
    }

    /** SSE 的空行结束事件，多行 data 以换行连接；EOF、失败及不完整均不能代替 completed。 */
    static Output stream(InputStream input) throws IOException {
        var lines=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8));
        var data=new StringBuilder(); var text=new StringBuilder();
        String event="";
        for(String line; (line=lines.readLine())!=null;) {
            if(line.startsWith("data:")) {
                if(!data.isEmpty()) data.append('\n');
                data.append(line.substring(5).replaceFirst("^ ",""));
            } else if(line.startsWith("event:")) event=line.substring(6).strip();
            else if(line.isEmpty()) {
                if(data.isEmpty()) { event=""; continue; }
                var row=PlanHttp.JSON.readTree(data.toString());
                String type=PlanHttp.field(row,"type");
                if(!event.isEmpty() && !event.equals(type)) throw new PlanHttp.Failure("响应事件类型冲突");
                switch(type) {
                    case "response.output_text.delta" -> {
                        if(!row.path("delta").isTextual()) throw new PlanHttp.Failure("输出格式错误");
                        text.append(row.path("delta").textValue());
                    }
                    case "response.completed" -> {
                        var response=row.path("response");
                        var observed=observation(response,text.toString());
                        if(!"completed".equals(response.path("status").asText()) || observed.text().isBlank()
                                || observed.model()==null)
                            throw terminalFailure("推理未完成",type,observed);
                        return observed;
                    }
                    case "error","response.failed","response.incomplete" -> {
                        var error=type.equals("response.failed") ? row.path("response").path("error")
                                : row.has("error") ? row.path("error") : row;
                        throw terminalFailure(PlanResponseError.reason(error,"推理未完成"),type,
                                observation(row.path("response"),""));
                    }
                    default -> { /* 生命周期、推理摘要等事件不会进入交付文本。 */ }
                }
                data.setLength(0); event="";
            }
        }
        throw new PlanHttp.Failure("响应流中断");
    }
}
