/* 以固定本地服务验证独立传输、证据完整性、超时和失败语义。每例均无需实际模型。 */
package researchradar;

import java.net.*;
import java.net.http.HttpRequest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static org.junit.jupiter.api.Assertions.*;

/** 测试比较实际接收次数、终止事件和用量，确保失败没有触发另一种收费方式。 */
class LocalProviderTest {
    private static LlmProvider.Choice choose(LocalProvider p) throws Exception {
        p.choose(p.revision(),p.models(p.revision()).getFirst());
        return p.selected();
    }
    /** 阻断非规范地址、隐藏的查询或路径。非法配置只在选择该服务时失败。 */
    @ParameterizedTest @ValueSource(strings={"https://127.0.0.1:8000/v1/","http://localhost:8000/v1/",
            "http://127.01.0.1:8/v1/","http://2130706433:80/v1/","http://[::1]:8/v1/",
            "http://127.0.0.1:65536/v1/","http://127.0.0.1:0/v1/","http://127.0.0.1:8/v1/?a=1",
            "http://127.0.0.1:8/v1/#fragment","http://remote@127.0.0.1:8/v1/","http://192.168.1.1:8/v1/",
            "file:///tmp/v1/","http://127.0.0.1:8/v1/../v1/","http://127.0.0.1:8/%76%31/"})
    void invalidDestination(String address) throws Exception {
        try(var http=new PlanHttp()) {
            var p=new LocalProvider(ProviderId.VLLM,address,"fixture-local",http);
            assertThrows(PlanHttp.Failure.class,()->p.models(p.revision()));
            assertFalse(p.status().connected()); assertFalse(p.status().notice().contains(address));
        }
    }
    /** 只有本实例的端口与协议端点可用。两个云厂商的原白名单仍然拒绝回环。 */
    @Test void routesArePinned() throws Exception {
        var endpoint=LocalEndpoint.parse(ProviderId.VLLM,"http://127.0.1.2:8000/v1");
        var allowed=HttpRequest.newBuilder(endpoint.base().resolve("models")).build();
        endpoint.verify(allowed);
        assertThrows(PlanHttp.Failure.class,()->endpoint.verify(HttpRequest.newBuilder(URI.create("http://127.0.1.2:8001/v1/models")).build()));
        assertThrows(PlanHttp.Failure.class,()->endpoint.verify(HttpRequest.newBuilder(endpoint.base().resolve("/api/chat")).build()));
        try(var http=new PlanHttp()) {
            var cloud=HttpRequest.newBuilder(allowed.uri()).header("Authorization","Bearer fixture");
            assertThrows(PlanHttp.Failure.class,()->http.read(cloud,1,100,ProviderId.OPENAI,s->s.read()));
        }
    }
    /** 一个未监听端口和一个空目录有不同状态，均不能发起推理。 */
    @ParameterizedTest @EnumSource(value=ProviderId.class,names={"OLLAMA","VLLM"})
    void unavailableAndEmpty(ProviderId id) throws Exception {
        String address;
        try(var http=new PlanHttp();var fixture=new LocalFixture(id,"")) {
            address=fixture.address; fixture.empty=true;
            var p=new LocalProvider(id,address,null,http);
            assertTrue(p.models(p.revision()).isEmpty()); assertTrue(p.status().connected());
            assertThrows(PlanHttp.Failure.class,p::selected);
            assertEquals(0,fixture.calls.get());
        }
        try(var http=new PlanHttp()) {
            var p=new LocalProvider(id,address,null,http);
            assertThrows(PlanHttp.Failure.class,()->p.models(p.revision())); assertFalse(p.status().connected());
        }
    }
    /** 通过拒绝所有代理选择的系统代理检验直连。跨实例旧修订、Ollama 多余密钥均不会出站。 */
    @ParameterizedTest @EnumSource(value=ProviderId.class,names={"OLLAMA","VLLM"})
    void directAndBound(ProviderId id) throws Exception {
        var original=ProxySelector.getDefault();
        var hits=new AtomicInteger();
        ProxySelector.setDefault(new ProxySelector() {
            public List<Proxy> select(URI target) { hits.incrementAndGet(); throw new AssertionError("到达系统代理"); }
            public void connectFailed(URI u,SocketAddress a,java.io.IOException e) { throw new AssertionError(); }
        });
        boolean ollama=id==ProviderId.OLLAMA;
        try(var http=new PlanHttp();var fixture=new LocalFixture(id,ollama?"":"fixture-local")) {
            var p=new LocalProvider(id,fixture.address,"fixture-local",http);
            var choice=choose(p);
            assertEquals(32768L,choice.target().contextWindow());
            assertEquals(fixture.address.replace("/v1/",ollama?"/api/chat":"/v1/responses"),choice.recipient());
            assertEquals(id.protocol(),choice.protocol());
            var wrong=new LlmProvider.Choice(id,choice.revision(),choice.target(),"","other",choice.protocol());
            assertThrows(PlanHttp.Failure.class,()->p.infer(wrong,"OK","Connection test"));
            var result=p.infer(choice,"only OK","Connection test");
            assertEquals("OK",result.text()); assertEquals("served-"+id.name(),result.model());
            assertEquals(ollama?"done:stop":"response.completed",result.terminal());
            assertEquals(17L,result.usage().get(ollama?"eval_count":"output_tokens"));
            var changed=new LocalProvider(id,fixture.address,"different",http);
            assertThrows(PlanHttp.Failure.class,()->changed.infer(choice,"OK","Connection test"));
            assertEquals(0,hits.get()); assertEquals(1,fixture.calls.get()); assertEquals(0,fixture.badRequests.get());
        } finally { ProxySelector.setDefault(original); }
    }
    /** 两种协议均检查断流和输出截断。保留终止时已知用量，内存诊断不带原始正文。 */
    @ParameterizedTest @EnumSource(value=ProviderId.class,names={"OLLAMA","VLLM"})
    void failuresRemainFailures(ProviderId id) throws Exception {
        try(var http=new PlanHttp();var fixture=new LocalFixture(id,"")) {
            var p=new LocalProvider(id,fixture.address,null,http);
            var choice=choose(p);
            for(var mode:List.of("cut","length","redirect","memory","failed")) {
                fixture.mode=mode;
                var failure=assertThrows(PlanHttp.Failure.class,()->p.infer(choice,"OK","Connection test"));
                assertTrue(failure.inferenceAttempted); assertFalse(failure.getMessage().contains("fixture-private"));
                switch(mode) {
                    case "cut" -> assertNull(failure.terminalEvent);
                    case "length" -> { assertNotNull(failure.terminalEvent); assertFalse(failure.observation.usage().isEmpty()); }
                    case "redirect" -> assertEquals(307,failure.httpStatus);
                    case "failed" -> {
                        assertTrue(failure.getMessage().contains("上下文"));
                        if(id==ProviderId.VLLM) assertEquals(42L,failure.observation.usage().get("input_tokens"));
                    }
                    case "memory" -> assertTrue(failure.getMessage().contains("内存"));
                    default -> fail();
                }
            }
            assertEquals(5,fixture.calls.get());
        }
    }
    /** 未知窗口按 UTF-8 字节限制材料，已知窗口预留回复和模板。两条拒绝路径都不发送正文。 */
    @ParameterizedTest @EnumSource(value=ProviderId.class,names={"OLLAMA","VLLM"})
    void rejectsOversizeBeforeSending(ProviderId id) throws Exception {
        try(var http=new PlanHttp();var fixture=new LocalFixture(id,"")) {
            var p=new LocalProvider(id,fixture.address,null,http);
            for(Integer context:Arrays.asList(null,512)) {
                fixture.context=context;
                var choice=choose(p);
                assertEquals(context==null?null:context.longValue(),choice.target().contextWindow());
                var fail=assertThrows(PlanHttp.Failure.class,()->p.infer(choice,"说明","页".repeat(3000)));
                assertFalse(fail.inferenceAttempted); assertEquals(0,fixture.calls.get());
            }
        }
    }
    /** 响应头到达后阻塞正文，确认完整交换超时并保留唯一请求计数。 */
    @Test void timeoutCoversBody() throws Exception {
        try(var http=new PlanHttp();var f=new LocalFixture(ProviderId.VLLM,"")) {
            var p=new LocalProvider(f.id,f.address,null,http,1); var c=choose(p); f.mode="slow";
            long start=System.nanoTime();
            var failure=assertThrows(PlanHttp.Failure.class,()->p.infer(c,"OK","Connection test"));
            assertTrue(failure.getMessage().contains("超时"),failure.getMessage());
            assertTrue((System.nanoTime()-start)/1e9<2.2); assertEquals(1,f.calls.get());
        }
    }
    /** 重放真实 Ollama 空目录外形，只有对应服务的显式 null 可解释为空。 */
    @ParameterizedTest @EnumSource(value=ProviderId.class,names={"OLLAMA","VLLM"})
    void actualNullCatalog(ProviderId id) throws Exception {
        try(var http=new PlanHttp();var f=new LocalFixture(id,"")) {
            f.nullCatalog=true;
            var p=new LocalProvider(id,f.address,null,http);
            if(id==ProviderId.OLLAMA) { assertTrue(p.models(p.revision()).isEmpty()); assertTrue(p.status().connected()); }
            else assertThrows(PlanHttp.Failure.class,()->p.models(p.revision()));
            assertEquals(0,f.calls.get());
        }
    }
    /** vLLM 拒绝错误密钥；输出计数触及预算时，即使收到 completed 也不能发布成功报告。 */
    @Test void vllmCredentialsAndOutputCap() throws Exception {
        try(var http=new PlanHttp();var f=new LocalFixture(ProviderId.VLLM,"fixture-local")) {
            var denied=new LocalProvider(f.id,f.address,"fixture-wrong",http);
            var error=assertThrows(PlanHttp.Failure.class,()->denied.models(denied.revision()));
            assertEquals(401,error.httpStatus); assertFalse(error.getMessage().contains("fixture"));
            var p=new LocalProvider(f.id,f.address,f.key,http); var c=choose(p); f.mode="cap";
            var capped=assertThrows(PlanHttp.Failure.class,()->p.infer(c,"OK","Connection test"));
            assertEquals("response.completed",capped.terminalEvent);
            assertEquals(2048L,capped.observation.usage().get("output_tokens")); assertEquals(1,f.calls.get());
        }
    }
    /** 即使云服务已选好同名模型，本地显存故障仍只结束这一个任务，不能触发收费回退。 */
    @Test void localFailureNeverUsesReadyCloud(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        var cloudServer=DataCiteFixtures.serve(x->{});
        var cloud=new KeyApiFixture(cloudServer,ProviderId.OPENAI);
        try(var http=LoopbackScanInitializer.fixtureHttp(DataCiteFixtures.endpoint(cloudServer));
            var ollama=new LocalFixture(ProviderId.OLLAMA,"");
            var session=new PlanSession(new PlanVault(directory),http,DataCiteFixtures.endpoint(cloudServer),uri->{})) {
            var openai=new ApiKeyProvider(ProviderId.OPENAI,cloud.key,http);
            var local=new LocalProvider(ProviderId.OLLAMA,ollama.address,null,http);
            var registry=new ProviderRegistry(new ChatGptProvider(session,http),openai,
                    new ApiKeyProvider(ProviderId.DEEPSEEK,null,http),local,new LocalProvider(ProviderId.VLLM,null,null,http));
            registry.switchTo(ProviderId.OPENAI);
            openai.choose(openai.revision(),openai.models(openai.revision()).getFirst());
            String obsolete=registry.status().choice();
            registry.switchTo(ProviderId.OLLAMA); choose(local);
            try(var jobs=new AnalysisJobs(registry,null,null)) {
                assertThrows(PlanHttp.Failure.class,()->jobs.start("",0,"test",0,0,true,obsolete));
                ollama.mode="memory";
                jobs.start("",0,"test",0,0,true,registry.status().choice());
                long deadline=System.nanoTime()+5_000_000_000L;
                while(jobs.task().active() && System.nanoTime()<deadline) Thread.sleep(10);
                assertFalse(jobs.task().active()); assertTrue(jobs.task().state().contains("内存"));
                assertEquals(1,jobs.task().requests()); assertEquals(1,ollama.calls.get()); assertEquals(0,cloud.responses.get());
                assertEquals(ProviderId.OLLAMA,registry.current().id());
            }
        } finally { cloudServer.stop(0); }
    }
    /** 无法确认旧 Ollama 的禁截断语义时，在发送材料前拒绝。 */
    @Test void rejectsOldOllama() throws Exception {
        try(var http=new PlanHttp();var f=new LocalFixture(ProviderId.OLLAMA,"")) {
            f.version="0.12.5";
            var p=new LocalProvider(f.id,f.address,null,http);
            assertThrows(PlanHttp.Failure.class,()->p.models(p.revision())); assertEquals(0,f.calls.get());
            f.version="0.12.6";
            assertEquals(1,p.models(p.revision()).size());
        }
    }
}
