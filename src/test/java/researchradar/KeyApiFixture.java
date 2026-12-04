/* 回环 OpenAI / DeepSeek API 的共同测试装置。两个路径各自核对 Bearer、参数与调用次数。 */
package researchradar;

import com.sun.net.httpserver.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** 使用同名合成模型检验身份隔离；中间推理故意放入无效 JSON，进入报告就会校验失败。 */
final class KeyApiFixture {
    final AtomicInteger models=new AtomicInteger(),responses=new AtomicInteger(),wrongKeys=new AtomicInteger();
    final String key;
    volatile int status=200;
    volatile String stream, errorCode;
    volatile String media="text/event-stream";
    private final ProviderId id;
    KeyApiFixture(HttpServer server,ProviderId id) {
        this.id=id;
        String name=id.name().toLowerCase(Locale.ROOT);
        key="fixture-"+name;
        server.createContext("/"+name+"/models",this::catalog);
        server.createContext("/"+name+"/responses",this::respond);
    }
    /** 401 的原始正文刻意包含合成密钥，以证明前端只接收固定脱敏诊断。 */
    private boolean authorized(HttpExchange x) throws IOException {
        if(("Bearer "+key).equals(x.getRequestHeaders().getFirst("Authorization"))) return true;
        wrongKeys.incrementAndGet(); PlanFixture.text(x,401,"private detail "+key); return false;
    }
    private void catalog(HttpExchange x) throws IOException {
        models.incrementAndGet();
        if(!authorized(x)) return;
        var rows=new ArrayList<Map<String,Object>>();
        rows.add(Map.of("id","fixture-model","object","model","name","合成文本模型","context_window",65536,
                "max_output_tokens",4096,"input_modalities",List.of("text"),"output_modalities",List.of("text")));
        rows.add(Map.of("id","fixture-other","object","model"));
        if(id==ProviderId.DEEPSEEK) rows.add(Map.of("id","fixture-audio","input_modalities",List.of("audio")));
        PlanFixture.json(x,Map.of("object","list","data",rows));
    }
    private void respond(HttpExchange x) throws IOException {
        responses.incrementAndGet();
        if(!authorized(x)) return;
        var body=PlanHttp.JSON.readTree(x.getRequestBody());
        var required=new HashSet<>(List.of("model","input","stream","max_output_tokens","instructions"));
        if(id==ProviderId.OPENAI) required.add("store");
        var keys=new HashSet<String>(); body.properties().forEach(entry->keys.add(entry.getKey()));
        int cap=id==ProviderId.DEEPSEEK && body.path("model").asText().equals("fixture-model")?4096:8192;
        if(!keys.equals(required) || !body.path("input").isTextual() || !body.path("stream").asBoolean() || body.path("store").asBoolean(false)
                || body.path("max_output_tokens").asInt()!=cap) { PlanFixture.text(x,400,"bad fixture body");return; }
        if(status!=200) {
            String diagnostic=errorCode==null?"private diagnostic "+key:PlanHttp.JSON.writeValueAsString(
                    Map.of("error",Map.of("type","insufficient_quota","code",errorCode,"message",key)));
            PlanFixture.text(x,status,diagnostic);
            return;
        }
        if(media!=null) x.getResponseHeaders().set("Content-Type",media);
        if(stream!=null) { PlanFixture.text(x,200,stream);return; }
        String reasoning=event(Map.of("type","response.reasoning_text.delta","delta","中间推理不得写入最终报告"));
        String answer=event(Map.of("type","response.output_text.delta","delta",PlanFixture.reportText(body)));
        String end=event(Map.of("type","response.completed","response",Map.of("status","completed",
                "model","returned-"+id.name(),"usage",Map.of("total_tokens",53,"output_tokens_details",Map.of("reasoning_tokens",7)))));
        PlanFixture.text(x,200,reasoning+answer+end);
    }
    static String event(Object body) throws IOException { return "data: "+PlanHttp.JSON.writeValueAsString(body)+"\n\n"; }
}
