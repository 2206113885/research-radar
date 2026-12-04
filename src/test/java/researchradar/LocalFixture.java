/* 固定回环推理服务。两个独立的真实端口验证方法、凭据和禁止截断参数，只生成合成科研报告。 */
package researchradar;

import com.sun.net.httpserver.*;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** 测试 JVM 管理此服务的生命周期。启动只绑定随机回环端口，完全不接触模型权重。 */
final class LocalFixture implements AutoCloseable {
    final HttpServer server;
    final String address;
    final ProviderId id;
    final String key;
    final AtomicInteger calls=new AtomicInteger(),badRequests=new AtomicInteger();
    volatile String version="0.40.10", mode="ok", received="";
    volatile boolean empty, nullCatalog;
    volatile Integer context=32768;

    LocalFixture(ProviderId id,String key) throws IOException {
        this.id=id; this.key=key;
        server=DataCiteFixtures.serve(x->PlanFixture.text(x,404,"fixture"));
        address="http://127.0.0.1:"+server.getAddress().getPort()+"/v1/";
        server.createContext("/api/version",x->PlanFixture.json(x,Map.of("version",version)));
        server.createContext("/api/ps",x->PlanFixture.json(x,Map.of("models",context==null?List.of():
                List.of(Map.of("name","fixture-model","context_length",context)))));
        server.createContext("/v1/models",x->{
            if(!auth(x)) return;
            if(nullCatalog) { PlanFixture.text(x,200,"{\"object\":\"list\",\"data\":null}"); return; }
            var row=new HashMap<String,Object>(); row.put("id","fixture-model");
            if(id==ProviderId.VLLM && context!=null) row.put("max_model_len",context);
            PlanFixture.json(x,Map.of("data",empty?List.of():List.of(row)));
        });
        server.createContext(id==ProviderId.OLLAMA?"/api/chat":"/v1/responses",this::infer);
    }
    private boolean auth(HttpExchange x) throws IOException {
        String bearer=x.getRequestHeaders().getFirst("Authorization");
        if(Objects.equals(key.isEmpty()?null:"Bearer "+key,bearer)) return true;
        badRequests.incrementAndGet();PlanFixture.text(x,401,"fixture confidential");return false;
    }
    /** 检查两种请求的真实字段集合，故意把无效科研 JSON 放在独立的思考字段。 */
    private void infer(HttpExchange x) throws IOException {
        calls.incrementAndGet();
        if(!auth(x)) return;
        boolean ollama=id==ProviderId.OLLAMA;
        var body=PlanHttp.JSON.readTree(x.getRequestBody());
        boolean valid=body.path("stream").asBoolean() && "fixture-model".equals(body.path("model").asText());
        if(ollama) {
            valid &= body.size()==6 && body.has("truncate") && !body.path("truncate").asBoolean(true)
                    && body.has("shift") && !body.path("shift").asBoolean(true) && body.at("/options/num_predict").asInt()>0;
            received=body.at("/messages/1/content").asText();
        } else {
            valid &= body.size()==7 && "disabled".equals(body.path("truncation").asText()) && !body.path("store").asBoolean(true);
            received=body.path("input").asText();
        }
        if(!valid) { badRequests.incrementAndGet(); PlanFixture.text(x,400,"invalid fixture fields");return; }
        if(mode.equals("memory")) { PlanFixture.text(x,500,"{\"error\":{\"message\":\"out of memory: fixture-private\"}}");return; }
        if(mode.equals("redirect")) { x.getResponseHeaders().set("Location","/unexpected"); PlanFixture.text(x,307,"");return; }
        x.getResponseHeaders().set("Content-Type",ollama?"application/x-ndjson":"text/event-stream");
        if(mode.equals("slow")) {
            try(x) {
                x.sendResponseHeaders(200,0); x.getResponseBody().write('\n'); x.getResponseBody().flush();
                try { Thread.sleep(2300); } catch(InterruptedException stop) {Thread.currentThread().interrupt();}
            }
            return;
        }
        if(mode.equals("failed")) {
            var error=Map.of("code","context_length_exceeded","message","input too long fixture-private");
            String failed=ollama?line(Map.of("error","input too long fixture-private")):
                    KeyApiFixture.event(Map.of("type","response.failed","response",Map.of("model","served-VLLM",
                            "error",error,"usage",Map.of("input_tokens",42))));
            PlanFixture.text(x,200,failed); return;
        }
        String answer=mode.equals("research")?ResearchEvaluationTest.answer(received).toString():
                PlanFixture.reportText(PlanHttp.JSON.createObjectNode().put("input",received));
        String model="served-"+id.name();
        if(ollama) {
            String first=line(Map.of("model",model,"done",false,"message",Map.of("role","assistant","thinking","PRIVATE THINK","content",answer)));
            String last=line(Map.of("model",model,"done",true,"done_reason",mode.equals("length")?"length":"stop",
                    "message",Map.of("role","assistant","content",""),"prompt_eval_count",97,"eval_count",17));
            PlanFixture.text(x,200,mode.equals("cut")?first:first+last);
        } else {
            String first=KeyApiFixture.event(Map.of("type","response.reasoning_text.delta","delta","PRIVATE THINK"))
                    +KeyApiFixture.event(Map.of("type","response.output_text.delta","delta",answer));
            boolean failed=mode.equals("length");
            String last=KeyApiFixture.event(Map.of("type",failed?"response.incomplete":"response.completed",
                    "response",Map.of("model",model,"status",failed?"incomplete":"completed","usage",Map.of("input_tokens",97,
                    "output_tokens",mode.equals("cap")?body.path("max_output_tokens").intValue():17))));
            PlanFixture.text(x,200,mode.equals("cut")?first:first+last);
        }
    }
    private static String line(Object row) throws IOException { return PlanHttp.JSON.writeValueAsString(row)+"\n"; }
    @Override public void close() { server.stop(0); }
}
