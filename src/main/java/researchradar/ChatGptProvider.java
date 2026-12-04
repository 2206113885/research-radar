/* ChatGPT 套餐目录与 Responses SSE。无工具、无 SDK 重试，输出只接受成功终止事件。 */
package researchradar;

import java.io.*;
import java.net.http.HttpRequest;
import java.util.*;

/** 对服务端输出做协议校验；科研证据及 JSON 结构另由分析业务验证。 */
final class ChatGptProvider implements LlmProvider.Configured {
    private final PlanSession sessions;
    private final PlanHttp http;
    /** 界面只能选择同一账户修订下本次已读取的可见模型。后台任务另持自己的不可变快照。 */
    private List<Model> catalogModels=List.of();
    private String catalogRevision="";

    ChatGptProvider(PlanSession sessions,PlanHttp http) {
        this.sessions=sessions; this.http=http;
    }
    @Override public ProviderId id() { return ProviderId.CHATGPT; }
    @Override public Status status() throws IOException { return sessions.status(); }
    @Override public String revision() throws IOException { return sessions.revision(); }
    @Override public synchronized void choose(String revision,Model model) throws IOException {
        if(!catalogRevision.equals(revision) || !catalogModels.contains(model)) throw new PlanHttp.Failure("模型不可用");
        sessions.select(revision,model.slug());
    }
    private HttpRequest.Builder request(String path,String registration) throws IOException {
        String bearer=sessions.access(registration);
        if(bearer.isBlank()) throw new PlanHttp.Failure("授权失败");
        return HttpRequest.newBuilder(id().endpoint(path)).header("Authorization","Bearer "+bearer);
    }
    /** 保留账户可见项的服务器顺序；后续选择只接受本目录中的真实 slug。 */
    @Override public synchronized List<Model> models(String registration) throws IOException {
        catalogModels=List.of();
        var catalog=http.json(request("models",registration)).path("models");
        if(!catalog.isArray()) throw new PlanHttp.Failure("模型目录格式错误");
        List<Model> models=new ArrayList<>();
        for(var row:catalog) if("list".equals(row.path("visibility").asText()))
            models.add(new Model(PlanHttp.field(row,"slug"),PlanHttp.field(row,"display_name")));
        catalogModels=List.copyOf(models);
        catalogRevision=registration;
        return catalogModels;
    }
    @Override public Choice selected() throws IOException {
        return sessions.selected();
    }
    /** 在序列化后的实际字节上实施预算，超限时由用户重新选择范围。 */
    @Override public Output infer(Choice choice,String instructions,String input) throws IOException {
        if(choice.provider()!=id()) throw new PlanHttp.Failure("确认的服务商不符");
        byte[] body=PlanHttp.JSON.writeValueAsBytes(Map.of("model",choice.model(),"instructions",instructions,
                "input",List.of(Map.of("role","user","content",input)),"store",false,"stream",true));
        if(body.length>PlanHttp.INPUT_BYTES) throw new PlanHttp.Failure("输入超过预算，请选择更小页码范围");
        var call=request("responses",choice.revision()).header("Content-Type","application/json")
                .header("Accept","text/event-stream").POST(HttpRequest.BodyPublishers.ofByteArray(body));
        return http.infer(call,id());
    }
}
