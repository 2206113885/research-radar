/* 用合成 RSA 身份、回环授权服务器和临时私有目录验证整个注册与推理协议。 */
package researchradar;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** 真实 TCP 及签名验证；生产账户、浏览器与会员用量均不参与测试。 */
class PlanSessionTest {
    @TempDir Path directory;
    private HttpServer server;
    private PlanFixture fixture;
    private PlanHttp http;
    private PlanSession session;
    private ChatGptProvider provider;
    private final AtomicReference<URI> browser=new AtomicReference<>();
    private final HttpClient client=HttpClient.newHttpClient();
    @BeforeEach void setup() throws Exception {
        server=DataCiteFixtures.serve(x->{});fixture=new PlanFixture(server);http=new PlanHttp();
        session=new PlanSession(new PlanVault(directory.resolve("vault")),http,fixture.issuer,browser::set);
        provider=new ChatGptProvider(session,http,fixture.issuer.resolve("/v1/"));
    }
    @AfterEach void close() { session.close();http.close();client.close();server.stop(0); }
    private HttpResponse<String> get(URI url) throws Exception {
        return client.send(HttpRequest.newBuilder(url).GET().build(),HttpResponse.BodyHandlers.ofString());
    }
    private URI begin() throws Exception {
        session.login();return URI.create(get(browser.get()).headers().firstValue("location").orElseThrow());
    }
    /** 动态注册仅首次使用。错误 state 不消费尝试，回调成功后立即关闭监听端口。 */
    @Test void registrationAndReturn() throws Exception {
        var callback=begin();String host=fixture.auth.get("ext_agent_host_id");
        assertTrue(host.startsWith("urn:uuid:"));assertEquals("dynamic_agent_client",fixture.auth.get("client_id"));
        assertEquals("S256",fixture.auth.get("code_challenge_method"));assertEquals("Research Radar",fixture.auth.get("agent_name_hint"));
        assertEquals(400,get(URI.create(callback.toString().replace(fixture.auth.get("state"),"incorrect"))).statusCode());
        assertTrue(session.status().waiting());assertEquals(200,get(callback).statusCode());assertFalse(session.status().waiting());
        assertThrows(IOException.class,()->get(callback));assertTrue(session.status().permitted());
        assertFalse(PlanHttp.JSON.writeValueAsString(session.status()).contains("fixture-access"));
        assertEquals("rw-------",PosixFilePermissions.toString(Files.getPosixFilePermissions(directory.resolve("vault/connection.json"))));
        session.logout(false);assertEquals(1,fixture.revocations.get());assertFalse(session.status().connected());
        var second=begin();assertEquals("fixture-registration",fixture.auth.get("client_id"));
        assertEquals(host,fixture.auth.get("ext_agent_host_id"));assertFalse(fixture.auth.containsKey("agent_name_hint"));
        assertEquals(200,get(second).statusCode());session.logout(true);assertFalse(session.status().registered());
    }
    @Test void identityWithoutInferenceScope() throws Exception {
        fixture.scope="openid";assertEquals(200,get(begin()).statusCode());assertTrue(session.status().connected());
        assertFalse(session.status().permitted());assertThrows(IOException.class,()->provider.models(session.revision()));
    }
    @Test void invalidSignatureAndDeniedConsent() throws Exception {
        fixture.corrupt=true;assertEquals(400,get(begin()).statusCode());assertFalse(session.status().connected());
        URI denied=URI.create(begin().toString()+"&error=access_denied");assertEquals(400,get(denied).statusCode());assertFalse(session.status().waiting());
    }
    /** 每个负例都重新签名，使失败来自指定声明，而非签名已损坏。 */
    @ParameterizedTest @ValueSource(strings={"iss","aud","exp","nonce","sub","iat"})
    void rejectsWrongClaim(String key) throws Exception {
        long now=Instant.now().getEpochSecond();
        var claims=new HashMap<String,Object>(Map.of("iss",fixture.issuer.toString(),"aud","client","exp",now+600,"nonce","value","sub","subject","iat",now));
        claims.put(key,switch(key){case "exp"->now-10;case "iat"->now+200;case "sub"->"";default->"different";});
        String jwt=fixture.signed(claims);
        assertThrows(IOException.class,()->OidcIdentity.verify(jwt,PlanHttp.JSON.valueToTree(fixture.jwks()),fixture.issuer.toString(),"client","value"));
    }
    @Test void concurrentRefreshAndLimitedUse() throws Exception {
        fixture.expires=5;assertEquals(200,get(begin()).statusCode());String registration=session.revision();
        try(var pool=Executors.newFixedThreadPool(2)) {
            var calls=pool.invokeAll(List.<Callable<List<LlmProvider.Model>>>of(()->provider.models(registration),()->provider.models(registration)));
            for(var result:calls) assertEquals(List.of(new LlmProvider.Model("fixture-model","合成测试模型")),result.get());
        }
        assertEquals(1,fixture.refreshes.get());assertThrows(IOException.class,()->provider.select(registration,"missing"));
        provider.select(registration,"fixture-model");var choice=provider.selected();
        assertEquals("OK",provider.infer(choice,"Return OK","Connection test").text());
        fixture.code=429;assertEquals("用量不足",assertThrows(IOException.class,()->provider.infer(choice,"OK","Connection test")).getMessage());
        assertEquals(2,fixture.responses.get());assertThrows(IOException.class,()->provider.infer(choice,"OK","x".repeat(400000)));
        assertEquals(2,fixture.responses.get());
    }
    @ParameterizedTest @ValueSource(strings={"error","response.failed","response.incomplete","eof"})
    void onlySuccessTerminalCounts(String terminal) {
        String data="data: {\"type\":\"response.output_text.delta\",\"delta\":\"OK\"}\n\n";
        if(!terminal.equals("eof")) data+="data: {\"type\":\""+terminal+"\"}\n\n";
        var input=new ByteArrayInputStream(data.getBytes(StandardCharsets.UTF_8));
        assertThrows(IOException.class,()->ChatGptProvider.stream(input));
    }
    @Test void multipleDataLinesAndTextDeltas() throws Exception {
        String stream=": keepalive\r\n\r\nevent: response.output_text.delta\r\ndata: {\"type\":\"response.output_text.delta\",\r\ndata: \"delta\":\"O\"}\r\n\r\n"
                +"data: {\"type\":\"response.output_text.delta\",\"delta\":\"K\"}\n\n"
                +"data: {\"type\":\"response.completed\",\"response\":{\"status\":\"completed\",\"model\":\"actual\"}}\n\n";
        assertEquals(new LlmProvider.Output("actual","OK",Map.of()),ChatGptProvider.stream(new ByteArrayInputStream(stream.getBytes(StandardCharsets.UTF_8))));
    }
    /** 用门闩暂停一次测试推理，第二次点击在接纳阶段就被拒绝。 */
    @Test void oneActiveJobAndNoQueue() throws Exception {
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        LlmProvider held=new LlmProvider() {
            public Choice selected() { return new Choice("local","test"); }
            public List<Model> models(String r) { return List.of(new Model("test","测试")); }
            public Output infer(Choice c,String instructions,String input) throws IOException {
                entered.countDown();
                try { if(!release.await(4,TimeUnit.SECONDS)) throw new IOException(); }
                catch(InterruptedException stop) {Thread.currentThread().interrupt();throw new IOException();}
                return new Output("test","OK",Map.of());
            }
        };
        try(var jobs=new AnalysisJobs(held,null,null)) {
            assertThrows(PlanHttp.Failure.class,()->jobs.start("",0,"test",0,0,true,"stale"));
            jobs.start("",0,"test",0,0,true,held.selected().fingerprint());
            assertTrue(entered.await(2,TimeUnit.SECONDS));
            assertThrows(PlanHttp.Failure.class,()->jobs.start("",0,"test",0,0,true,held.selected().fingerprint()));
            release.countDown();
        }
    }
    @Test void bodyDeadlineAndReadBudget() throws Exception {
        server.createContext("/slow",x->{try(x){x.sendResponseHeaders(200,100);x.getResponseBody().write(1);x.getResponseBody().flush();
            try {Thread.sleep(2000);} catch(InterruptedException stop){Thread.currentThread().interrupt();}}});
        long start=System.nanoTime();
        assertThrows(IOException.class,()->http.read(HttpRequest.newBuilder(fixture.issuer.resolve("/slow")),1,200,InputStream::readAllBytes));
        assertTrue(System.nanoTime()-start<TimeUnit.MILLISECONDS.toNanos(1800));
        assertThrows(IOException.class,()->http.read(HttpRequest.newBuilder(fixture.issuer.resolve("/.well-known/jwks.json")),5,3,InputStream::readAllBytes));
    }
}
