/* 仅用于固定回归的本机 OAuth 签发者。RSA 私钥每例生成，全部令牌、目录和模型文字均为合成。 */
package researchradar;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/** 同一随机回环服务提供授权、交换、刷新、目录、推理与撤销；拒绝错误客户端或 PKCE。 */
final class PlanFixture {
    final URI issuer;
    final KeyPair pair;
    final AtomicInteger responses=new AtomicInteger(), refreshes=new AtomicInteger(), revocations=new AtomicInteger();
    volatile Map<String,String> auth=Map.of();
    volatile String scope=PlanSession.DIRECT;
    volatile int expires=3600,code=200;
    volatile boolean corrupt;
    /** 仅覆盖合成推理响应，用来向相同端点注入不同的 HTTP 与 SSE 故障。 */
    volatile String responseBody,mediaType;
    PlanFixture(HttpServer server) throws Exception {
        issuer=URI.create("http://127.0.0.1:"+server.getAddress().getPort());
        var gen=KeyPairGenerator.getInstance("RSA");gen.initialize(2048);pair=gen.generateKeyPair();
        server.createContext("/api/accounts/authorize",x->{
            auth=form(x.getRequestURI().getRawQuery());
            var fields=new HashMap<>(Map.of("state",auth.get("state"),"code","synthetic-code"));
            if("dynamic_agent_client".equals(auth.get("client_id"))) fields.put("client_id","fixture-registration");
            x.getResponseHeaders().set("Location",auth.get("redirect_uri")+"?"+PlanHttp.form(fields));
            x.sendResponseHeaders(302,-1);x.close();
        });
        server.createContext("/.well-known/jwks.json",x->json(x,jwks()));
        server.createContext("/.well-known/openid-configuration",x->json(x,Map.of("revocation_endpoint",issuer+"/revoke")));
        server.createContext("/revoke",x->{revocations.incrementAndGet();text(x,200,"");});
        server.createContext("/api/accounts/oauth/token",x->{
            var f=form(new String(x.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
            if(!"fixture-registration".equals(f.get("client_id")) || !PlanSession.RESOURCE.equals(f.get("resource"))) {
                text(x,400,"wrong registration");return;
            }
            if("refresh_token".equals(f.get("grant_type"))) {
                refreshes.incrementAndGet();
                json(x,Map.of("token_type","Bearer","expires_in",3600,"access_token","fixture-access",
                        "refresh_token","rotated","scope",scope)); return;
            }
            if(!auth.get("redirect_uri").equals(f.get("redirect_uri")) || !auth.get("code_challenge").equals(
                    b64(Fingerprints.digest(f.get("code_verifier").getBytes(StandardCharsets.US_ASCII))))) {
                text(x,400,"wrong challenge");return;
            }
            try { json(x,Map.of("token_type","Bearer","expires_in",expires,"access_token","fixture-access",
                    "scope",scope,"refresh_token","fixture-refresh","id_token",jwt(auth.get("nonce")))); }
            catch(GeneralSecurityException failure) { throw new IOException(failure); }
        });
        server.createContext("/v1/models",x->{
            if(!"Bearer fixture-access".equals(x.getRequestHeaders().getFirst("Authorization"))) {
                text(x,401,"incorrect catalog identity"); return;
            }
            json(x,Map.of("models",List.of(Map.of("visibility","hide"),
                    Map.of("visibility","list","slug","fixture-model","display_name","合成测试模型"))));
        });
        server.createContext("/v1/responses",this::response);
    }
    static Map<String,String> form(String query) {
        var result=new HashMap<String,String>();
        for(String field:query.split("&")) {
            var parts=field.split("=",2);
            result.put(parts[0],URLDecoder.decode(parts[1],StandardCharsets.UTF_8));
        }
        return result;
    }
    static String b64(byte[] input) { return Base64.getUrlEncoder().withoutPadding().encodeToString(input); }
    Object jwks() {
        var pub=(RSAPublicKey)pair.getPublic();
        return Map.of("keys",List.of(Map.of("kid","test","kty","RSA","n",b64(pub.getModulus().toByteArray()),"e",b64(pub.getPublicExponent().toByteArray()))));
    }
    String jwt(String nonce) throws GeneralSecurityException,IOException {
        long now=Instant.now().getEpochSecond();
        return signed(Map.of("iss",issuer.toString(),"sub","fixture-user","aud","fixture-registration","exp",now+900,"iat",now,"nonce",nonce));
    }
    String signed(Map<String,Object> claims) throws GeneralSecurityException,IOException {
        var payload=b64(PlanHttp.JSON.writeValueAsBytes(Map.of("alg","RS256","kid","test")))+"."+b64(PlanHttp.JSON.writeValueAsBytes(claims));
        var sig=Signature.getInstance("SHA256withRSA");sig.initSign(pair.getPrivate());sig.update(payload.getBytes(StandardCharsets.US_ASCII));
        var bytes=sig.sign();if(corrupt) bytes[0]^=1;
        return payload+"."+b64(bytes);
    }
    /** 验证客户端只提交受支持字段；固定输出引用真正收到的页正文，没有外部网络调用。 */
    private void response(HttpExchange x) throws IOException {
        responses.incrementAndGet();
        var body=PlanHttp.JSON.readTree(x.getRequestBody());
        if(!"Bearer fixture-access".equals(x.getRequestHeaders().getFirst("Authorization")) || body.size()!=5
                || body.path("store").asBoolean(true) || !body.path("stream").asBoolean() || !body.path("input").isArray()
                || !"fixture-model".equals(body.path("model").asText())) {text(x,400,"wrong request");return;}
        if(responseBody!=null) {
            if(mediaType!=null) x.getResponseHeaders().set("Content-Type",mediaType);
            x.getResponseHeaders().set("x-request-id","req_fixture123");
            text(x,code,responseBody);return;
        }
        if(code!=200) {text(x,code,"secret error");return;}
        String output=reportText(body);
        x.getResponseHeaders().set("Content-Type","text/event-stream");
        String delta=PlanHttp.JSON.writeValueAsString(Map.of("type","response.output_text.delta","delta",output));
        String end=PlanHttp.JSON.writeValueAsString(Map.of("type","response.completed","response",
                Map.of("status","completed","model","fixture-model","usage",Map.of("total_tokens",42))));
        text(x,200,"data: "+delta+"\n\ndata: "+end+"\n\n");
    }
    /** 三家合成服务使用相同输入生成确定性科研报告，以检查存储与身份来源。 */
    static String reportText(com.fasterxml.jackson.databind.JsonNode body) throws IOException {
        String input=body.path("input").isTextual()?body.path("input").textValue():body.at("/input/0/content").textValue();
        String output="OK";
        if(!input.equals("Connection test")) {
            var s=PlanHttp.JSON.readValue(input,PaperAnalysis.Snapshot.class);
            boolean abs=s.mode().equals("abstract");
            int page=abs?0:s.pages().keySet().stream().filter(p->!s.pages().get(p).isBlank()).sorted().findFirst().orElseThrow();
            String quote=abs?s.paper().title():s.pages().get(page).strip();
            var claims=(abs?PaperAnalysis.ABSTRACT:PaperAnalysis.FULL).stream().map(section->
                    Map.of("section",section,"kind","作者事实","statement","合成报告，用于界面与引用核验。","page",page,"quote",quote)).toList();
            output=PlanHttp.JSON.writeValueAsString(Map.of("baseId",s.paper().baseId(),"version",s.paper().version(),
                    "hash",HexFormat.of().formatHex(Fingerprints.digest(input.getBytes(StandardCharsets.UTF_8))),"claims",claims));
        }
        return output;
    }
    static void json(HttpExchange x,Object body) throws IOException { text(x,200,PlanHttp.JSON.writeValueAsString(body)); }
    static void text(HttpExchange x,int status,String body) throws IOException {
        try(x) { var bytes=body.getBytes(StandardCharsets.UTF_8);x.sendResponseHeaders(status,bytes.length);x.getResponseBody().write(bytes); }
    }
}
