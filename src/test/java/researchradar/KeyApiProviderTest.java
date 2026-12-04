/* 密钥服务的固定协议回归。使用两个独立的回环端点、合成凭据和可精确计数的响应。 */
package researchradar;

import com.sun.net.httpserver.HttpServer;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;

/** 在同一运行实例中让两个厂商返回同名模型，验证确认、真实请求的目的地与终态。 */
class KeyApiProviderTest {
    @TempDir Path directory;
    private HttpServer server;
    private PlanHttp http;
    private KeyApiFixture openai,deepseek;

    /** 测试只替换传输目的地，保留生产请求构造、守卫、Java HTTP 以及 SSE 解析。 */
    @BeforeEach void prepare() throws Exception {
        server=DataCiteFixtures.serve(x->{});
        openai=new KeyApiFixture(server,ProviderId.OPENAI);
        deepseek=new KeyApiFixture(server,ProviderId.DEEPSEEK);
        http=LoopbackScanInitializer.fixtureHttp(DataCiteFixtures.endpoint(server));
    }
    @AfterEach void release() { http.close(); server.stop(0); }
    private ProviderRegistry registry(ChatGptProvider member,ApiKeyProvider open,ApiKeyProvider deep) {
        return new ProviderRegistry(member,open,deep,new LocalProvider(ProviderId.OLLAMA,null,null,http),
                new LocalProvider(ProviderId.VLLM,null,null,http));
    }
    private KeyApiFixture fixture(ProviderId id) { return id==ProviderId.OPENAI?openai:deepseek; }
    private ApiKeyProvider configured(ProviderId id) { return new ApiKeyProvider(id,fixture(id).key,http); }
    /** 真实经过目录认证再选择第一项，避免直接构造一个生产页面无法选中的型号。 */
    private LlmProvider.Choice choose(ApiKeyProvider provider) throws Exception {
        var catalog=provider.models(provider.revision());
        assertEquals(List.of("fixture-model","fixture-other"),catalog.stream().map(LlmProvider.Model::slug).toList());
        provider.choose(provider.revision(),catalog.getFirst());
        return provider.selected();
    }
    /** 未配置不会联网；错误密钥的 401 即使带自由正文，也只能变为本地脱敏提示。 */
    @ParameterizedTest @EnumSource(value=ProviderId.class,names={"OPENAI","DEEPSEEK"})
    void missingAndInvalidKey(ProviderId id) throws Exception {
        var missing=new ApiKeyProvider(id,null,http);
        assertFalse(missing.status().configured());
        assertThrows(PlanHttp.Failure.class,()->missing.models(missing.revision()));
        assertEquals(0,fixture(id).models.get());
        var invalid=new ApiKeyProvider(id,"fixture-invalid",http);
        assertTrue(invalid.status().configured());
        var failure=assertThrows(PlanHttp.Failure.class,()->invalid.models(invalid.revision()));
        assertEquals(401,failure.httpStatus); assertEquals(1,fixture(id).wrongKeys.get());
        assertFalse(invalid.status().permitted()); assertFalse(failure.getMessage().contains("fixture-"));
        assertEquals(0,fixture(id).responses.get());
    }
    /** 核对目录限制、最终文本与厂商原样返回的分项用量；拒绝跨实例复用凭据修订。 */
    @ParameterizedTest @EnumSource(value=ProviderId.class,names={"OPENAI","DEEPSEEK"})
    void catalogBudgetAndCompleted(ProviderId id) throws Exception {
        var provider=configured(id);
        var choice=choose(provider);
        assertEquals(id==ProviderId.DEEPSEEK?65536L:null,choice.target().contextWindow());
        assertEquals(id==ProviderId.DEEPSEEK?4096:null,choice.target().maxOutputTokens());
        var observed=provider.infer(choice,"Return OK","Connection test");
        assertEquals("OK",observed.text()); assertEquals("returned-"+id.name(),observed.model());
        assertEquals(Map.of("total_tokens",53L,"output_tokens_details.reasoning_tokens",7L),observed.usage());
        assertThrows(PlanHttp.Failure.class,()->configured(id).infer(choice,"OK","Connection test"));
        var over=assertThrows(PlanHttp.Failure.class,()->provider.infer(choice,"OK","x".repeat(PlanHttp.INPUT_BYTES)));
        assertFalse(over.inferenceAttempted); assertEquals(1,fixture(id).responses.get());
        assertEquals(0,fixture(id).wrongKeys.get());
    }
    /** 不完整、失败、断流及错误媒体类型逐次手工调用，每次最多一次 POST，保留已知失败用量。 */
    @ParameterizedTest @EnumSource(value=ProviderId.class,names={"OPENAI","DEEPSEEK"})
    void terminalAndProtocolFailures(ProviderId id) throws Exception {
        var provider=configured(id);
        var choice=choose(provider);
        var remote=fixture(id);
        for(String event:List.of("response.failed","response.incomplete")) {
            remote.stream=KeyApiFixture.event(Map.of("type",event,"response",Map.of("model","synthetic",
                    "usage",Map.of("input_tokens",21),"error",Map.of("code","model_not_found","message",remote.key))));
            var error=assertThrows(PlanHttp.Failure.class,()->provider.infer(choice,"OK","Connection test"));
            assertEquals(event,error.terminalEvent); assertTrue(error.inferenceAttempted);
            assertEquals(Map.of("input_tokens",21L),error.observation.usage()); assertEquals("",error.observation.text());
            assertFalse(error.getMessage().contains(remote.key));
        }
        remote.stream=KeyApiFixture.event(Map.of("type","response.output_text.delta","delta","partial"));
        var truncated=assertThrows(PlanHttp.Failure.class,()->provider.infer(choice,"OK","Connection test"));
        assertNull(truncated.terminalEvent); assertNull(truncated.observation);
        remote.media=null; remote.stream=null;
        assertTrue(assertThrows(PlanHttp.Failure.class,()->provider.infer(choice,"OK","Connection test")).getMessage().contains("不是 SSE"));
        remote.status=401;
        assertThrows(PlanHttp.Failure.class,()->provider.infer(choice,"OK","Connection test"));
        assertFalse(provider.status().connected()); assertThrows(PlanHttp.Failure.class,provider::selected);
        assertEquals(5,remote.responses.get());
    }
    /** 在两个服务商之间来回切换也不会复活确认。执行中的旧任务按原厂商发送一次，失败没有收费回退。 */
    @Test void choicesStayPinnedAndExpire() throws Exception {
        var a=configured(ProviderId.OPENAI); var d=configured(ProviderId.DEEPSEEK);
        var member=new ChatGptProvider(new PlanSession(new PlanVault(directory),http,DataCiteFixtures.endpoint(server),uri->{}),http);
        var registry=registry(member,a,d);
        assertEquals(ProviderId.CHATGPT,registry.current().id());
        registry.switchTo(ProviderId.OPENAI); choose(a);
        var original=registry.selected();
        assertEquals(original.fingerprint(),registry.status().choice());
        registry.switchTo(ProviderId.DEEPSEEK); choose(d);
        assertEquals(original.model(),registry.selected().model()); assertNotEquals(original.fingerprint(),registry.status().choice());
        try(var jobs=new AnalysisJobs(registry,null,null)) {
            assertThrows(PlanHttp.Failure.class,()->jobs.start("",0,"test",0,0,true,original.fingerprint()));
            assertNull(jobs.task());
        }
        openai.status=429;
        var limited=assertThrows(PlanHttp.Failure.class,()->registry.infer(original,"OK","Connection test"));
        assertTrue(limited.getMessage().contains("限流")); assertFalse(limited.getMessage().contains(openai.key));
        deepseek.status=402;
        var exhausted=assertThrows(PlanHttp.Failure.class,()->registry.infer(registry.selected(),"OK","Connection test"));
        assertTrue(exhausted.getMessage().contains("额度不足"));
        assertThrows(PlanHttp.Failure.class,()->d.infer(original,"OK","Connection test"));
        registry.switchTo(ProviderId.OPENAI);
        assertNotEquals(original.fingerprint(),registry.selected().fingerprint());
        assertEquals(1,openai.responses.get()); assertEquals(1,deepseek.responses.get());
        assertEquals(0,openai.wrongKeys.get()+deepseek.wrongKeys.get());
    }
    /** HTTP 429 既能表示瞬时限流也能表示已触及支出或余额限制，逐个实收错误码核对恢复提示。 */
    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({
        "credit_balance_exhausted,组织预付额度已用尽",
        "organization_usage_limit_exceeded,组织用量上限",
        "organization_spend_limit_exceeded,组织支出上限",
        "project_spend_limit_exceeded,项目支出上限",
        "api_key_spend_limit_exceeded,月度支出上限",
        "rate_limit_exceeded,限流"
    })
    void openAiBillingAndRateLimits(String code,String hint) throws Exception {
        var provider=configured(ProviderId.OPENAI);
        var choice=choose(provider);
        openai.status=429; openai.errorCode=code;
        var failure=assertThrows(PlanHttp.Failure.class,()->provider.infer(choice,"OK","Connection test"));
        assertEquals(429,failure.httpStatus); assertTrue(failure.getMessage().contains(hint));
        assertFalse(failure.getMessage().contains(openai.key)); assertEquals(1,openai.responses.get());
        assertEquals(0,deepseek.responses.get());
    }
    /** 工作线程在推理前等待门闩，模拟另一页已经切换目标厂商。数据库以外的真实任务路径只调用原厂商。 */
    @Test void acceptedTaskUsesCapturedProvider() throws Exception {
        var a=configured(ProviderId.OPENAI); var d=configured(ProviderId.DEEPSEEK);
        var entered=new java.util.concurrent.CountDownLatch(1);
        var proceed=new java.util.concurrent.CountDownLatch(1);
        try(var session=new PlanSession(new PlanVault(directory),http,DataCiteFixtures.endpoint(server),uri->{})) {
            var registry=registry(new ChatGptProvider(session,http),a,d);
            registry.switchTo(ProviderId.OPENAI); choose(a);
            LlmProvider paused=new LlmProvider() {
                public List<Model> models(String revision) throws java.io.IOException { return registry.models(revision); }
                public Choice selected() throws java.io.IOException { return registry.selected(); }
                public Output infer(Choice choice,String instructions,String input) throws java.io.IOException {
                    entered.countDown();
                    try { assertTrue(proceed.await(5,java.util.concurrent.TimeUnit.SECONDS)); }
                    catch(InterruptedException interrupted) {
                        Thread.currentThread().interrupt(); throw new java.io.IOException("测试等待被中断");
                    }
                    return registry.infer(choice,instructions,input);
                }
            };
            try(var jobs=new AnalysisJobs(paused,null,null)) {
                jobs.start("",0,"test",0,0,true,registry.status().choice());
                assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
                registry.switchTo(ProviderId.DEEPSEEK); choose(d);
                proceed.countDown();
                long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
                while(jobs.task().active() && System.nanoTime()<deadline) Thread.sleep(10);
                var result=jobs.task();
                assertEquals("连接测试成功",result.state()); assertEquals("OpenAI API",result.provider());
                assertEquals("returned-OPENAI",result.actualModel()); assertEquals(1,result.requests());
                assertEquals(1,openai.responses.get()); assertEquals(0,deepseek.responses.get());
            } finally { proceed.countDown(); }
        }
    }
    /** 即使内部调用误传未知地址、明文、查询参数、错误方法或竞争厂商端点，也应在打开连接前失败。 */
    @Test void credentialsCannotLeaveOfficialRoute() {
        try(var guard=new PlanHttp((id,call)->{throw new AssertionError("禁止传输");})) {
            for(var uri:List.of("https://example.invalid/v1/models","http://api.openai.com/v1/models",
                    "https://api.openai.com/v1/models?key=x","https://api.deepseek.com/models",
                    "https://api.openai.com/v1/responses")) {
                var call=HttpRequest.newBuilder(URI.create(uri)).header("Authorization","Bearer fixture");
                var error=assertThrows(PlanHttp.Failure.class,()->guard.read(call,1,100,ProviderId.OPENAI,s->s.read()));
                assertTrue(error.getMessage().contains("固定"));
            }
            assertThrows(IllegalArgumentException.class,()->ProviderId.DEEPSEEK.endpoint("https://example.invalid"));
        }
    }
    /** 307 仍然是一次失败。被重定向地址的计数保持零，验证真实 HTTP 客户端不会转发 Bearer。 */
    @Test void redirectNeverForwardsKey() throws Exception {
        var destination=new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/redirect-target",x->{destination.incrementAndGet();PlanFixture.text(x,200,"{}");});
        server.removeContext("/openai/models");
        server.createContext("/openai/models",x->{x.getResponseHeaders().set("Location","/redirect-target");PlanFixture.text(x,307,"redirect");});
        var provider=configured(ProviderId.OPENAI);
        var failure=assertThrows(PlanHttp.Failure.class,()->provider.models(provider.revision()));
        assertEquals(307,failure.httpStatus); assertEquals(0,destination.get());
    }
}
