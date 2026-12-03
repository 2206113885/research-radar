/* ChatGPT 公开客户端。独立监听器只在单次授权期间存在；业务控制器不接收授权码。 */
package researchradar;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** 管理一个活跃注册；断开可保留注册用于重登，也可忘记注册后添加另一工作区。 */
final class PlanSession implements AutoCloseable {
    static final String RESOURCE = "https://api.openai.com/v1";
    static final String DIRECT = "chatgpt.tokens.use.direct";
    private static final String DYNAMIC = "dynamic_agent_client";
    private static final String CALLBACK = "/auth/callback";
    private final PlanVault vault;
    private final PlanHttp http;
    private final URI issuer;
    private final Browser browser;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
    private Attempt pending;
    private String notice = "";
    /** 浏览器打开器可由固定测试替代，不将授权 URL 暴露给业务 API。 */
    interface Browser { void open(URI uri) throws IOException; }
    private record Attempt(HttpServer server,String redirect,String state,String nonce,String verifier,
                           String client,String subject,String revision,long deadline) {}
    record Status(boolean connected,boolean permitted,boolean waiting,String notice,String selection,boolean registered,String choice,String account) {}
    PlanSession(PlanVault vault,PlanHttp http,URI issuer,Browser browser) {
        this.vault=vault; this.http=http; this.issuer=issuer; this.browser=browser;
    }
    private static String random() {
        byte[] bytes=new byte[32]; new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
    private static boolean permitted(ObjectNode s) {
        return Arrays.asList(s.path("scope").asText("").split("\\s+")).contains(DIRECT);
    }
    synchronized Status status() throws IOException {
        return vault.access(false,s -> new Status(s.has("access_token"),s.has("access_token") && permitted(s),
                pending!=null,notice,s.path("selection").asText(""),s.has("client"),
                s.has("selection") ? new LlmProvider.Choice(s.path("revision").asText(),s.path("selection").asText()).fingerprint() : "",
                s.has("subject") ? HexFormat.of().formatHex(Fingerprints.digest((s.path("subject").asText()+"\n"+s.path("client").asText())
                        .getBytes(StandardCharsets.UTF_8)),0,5) : ""));
    }
    /** 绑定数字 IPv4 随机端口后再启动系统浏览器；超时任务仅能终结自己的尝试。 */
    synchronized void login() throws IOException {
        if (pending!=null) throw new PlanHttp.Failure("正在等待授权");
        var saved = vault.access(true,s -> {
            if (!s.has("host")) s.put("host","urn:uuid:"+UUID.randomUUID());
            return s.deepCopy();
        });
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),2);
        var a = new Attempt(server,"http://127.0.0.1:"+server.getAddress().getPort()+CALLBACK,random(),random(),
                random(),saved.path("client").asText(DYNAMIC),saved.path("subject").asText(""),saved.path("revision").asText(""),System.nanoTime()+TimeUnit.SECONDS.toNanos(180));
        pending=a;
        var params=new HashMap<String,String>();
        params.put("ext_agent_host_id",saved.path("host").asText());
        params.put("client_id",a.client());
        if(a.client().equals(DYNAMIC)) params.put("agent_name_hint","Research Radar");
        if(saved.has("id_token")) params.put("id_token_hint",saved.path("id_token").textValue());
        params.put("response_type","code"); params.put("redirect_uri",a.redirect());
        params.put("scope","openid profile email offline_access resource.invoke "+DIRECT);
        params.put("resource",RESOURCE); params.put("state",a.state()); params.put("nonce",a.nonce());
        params.put("code_challenge_method","S256");
        params.put("code_challenge",Base64.getUrlEncoder().withoutPadding().encodeToString(Fingerprints.digest(a.verifier().getBytes(StandardCharsets.US_ASCII))));
        server.createContext(CALLBACK,x -> callback(x,a));
        server.start();
        timer.schedule(()->expire(a),180,TimeUnit.SECONDS);
        try { browser.open(issuer.resolve("/api/accounts/authorize?"+PlanHttp.form(params))); notice="等待系统浏览器授权"; }
        catch (IOException | RuntimeException failure) { end(); throw new PlanHttp.Failure("无法打开系统浏览器"); }
    }
    private synchronized void expire(Attempt a) { if(pending==a) { end(); notice="授权等待已超时"; } }
    private void end() { if(pending!=null) pending.server().stop(0); pending=null; }
    /** 错误 state 不消费有效尝试；只有与原请求匹配的返回才可以交换一次授权码。 */
    private synchronized void callback(HttpExchange x,Attempt a) throws IOException {
        boolean consume=false;
        int status=400;
        try {
            if(pending!=a || System.nanoTime()>=a.deadline() || !"GET".equals(x.getRequestMethod()) || !CALLBACK.equals(x.getRequestURI().getRawPath())
                    || !List.of("127.0.0.1:"+a.server().getAddress().getPort()).equals(x.getRequestHeaders().get("Host")))
                throw new IOException();
            var params=new HashMap<String,String>();
            String query=x.getRequestURI().getRawQuery();
            if(query==null || query.length()>16384) throw new IOException();
            for(String pair:query.split("&")) {
                var parts=pair.split("=",2);
                if(parts.length!=2 || params.put(URLDecoder.decode(parts[0],StandardCharsets.UTF_8),
                        URLDecoder.decode(parts[1],StandardCharsets.UTF_8))!=null) throw new IOException();
            }
            if(!a.state().equals(params.get("state"))) throw new IOException();
            consume=true;
            if(params.containsKey("error")) throw new PlanHttp.Failure("授权未获准");
            String client=params.getOrDefault("client_id",a.client());
            if(client.isBlank() || client.equals(DYNAMIC) || !DYNAMIC.equals(a.client()) && !client.equals(a.client())
                    || params.getOrDefault("code","").isBlank()) throw new PlanHttp.Failure("客户端注册不一致");
            var tokens=token(Map.of("grant_type","authorization_code","client_id",client,"code",params.get("code"),
                    "code_verifier",a.verifier(),"redirect_uri",a.redirect(),"resource",RESOURCE));
            String identity=identity(tokens,client,a.nonce());
            if(!a.subject().isEmpty() && !a.subject().equals(identity)) throw new PlanHttp.Failure("注册账户不一致");
            vault.access(true,s -> {
                if(!a.revision().equals(s.path("revision").asText(""))) throw new PlanHttp.Failure("连接已更改，请重新授权");
                s.put("client",client).put("subject",identity).put("revision",random());
                s.remove(List.of("scope","refresh_token","selection"));
                replace(s,tokens);
                return null;
            });
            status=200; notice="已完成身份验证";
        } catch (Exception failure) { if(consume) notice=failure instanceof PlanHttp.Failure ? failure.getMessage() : "授权失败"; }
        finally {
            try (x) {
                x.getResponseHeaders().set("Cache-Control","no-store");
                x.getResponseHeaders().set("Referrer-Policy","no-referrer");
                x.getResponseHeaders().set("Content-Security-Policy","default-src 'none'");
                byte[] body="Return to Research Radar to check the connection.".getBytes(StandardCharsets.US_ASCII);
                x.sendResponseHeaders(status,body.length); x.getResponseBody().write(body);
            } finally { if(consume) end(); }
        }
    }
    private JsonNode token(Map<String,String> form) throws IOException {
        return http.json(PlanHttp.postForm(issuer.resolve("/api/accounts/oauth/token"),form));
    }
    private String identity(JsonNode tokens,String client,String nonce) throws IOException {
        return OidcIdentity.verify(PlanHttp.field(tokens,"id_token"),
                http.json(HttpRequest.newBuilder(issuer.resolve("/.well-known/jwks.json"))),issuer.toString(),client,nonce);
    }
    /** 一次替换访问凭据和可能轮换的刷新凭据；省略 scope 的 refresh 延续上次授予的权限。 */
    private static void replace(ObjectNode s,JsonNode tokens) throws IOException {
        long seconds=tokens.path("expires_in").asLong(0);
        if(seconds<=0 || seconds>31536000 || !"Bearer".equalsIgnoreCase(PlanHttp.field(tokens,"token_type")))
            throw new PlanHttp.Failure("令牌响应无效");
        s.put("access_token",PlanHttp.field(tokens,"access_token")).put("expiry",Instant.now().getEpochSecond()+seconds);
        for(String key:List.of("refresh_token","id_token","scope")) if(tokens.has(key)) s.put(key,PlanHttp.field(tokens,key));
    }
    /** 以注册修订标识约束模型选择、目录与推理。刷新在固定文件锁内完成。 */
    String access(String revision) throws IOException {
        return vault.access(false,s -> {
            if(!s.has("access_token") || !permitted(s) || !revision.equals(s.path("revision").textValue()))
                throw new PlanHttp.Failure("授权失败");
            if(s.path("expiry").asLong()<=Instant.now().getEpochSecond()+45) {
                if(!s.has("refresh_token")) throw new PlanHttp.Failure("需要重新授权");
                var tokens=token(Map.of("grant_type","refresh_token","client_id",PlanHttp.field(s,"client"),
                        "refresh_token",PlanHttp.field(s,"refresh_token"),"resource",RESOURCE));
                if(tokens.has("id_token") && !identity(tokens,s.path("client").asText(),null).equals(s.path("subject").asText()))
                    throw new PlanHttp.Failure("刷新身份不一致");
                replace(s,tokens);
            }
            return permitted(s) ? PlanHttp.field(s,"access_token") : "";
        });
    }
    /** 原子捕获用户选定的模型及安装注册，后台线程稍后使用同一选择。 */
    LlmProvider.Choice selected() throws IOException {
        return vault.access(false,s -> {
            if(!permitted(s) || !s.has("access_token")) throw new PlanHttp.Failure("授权失败");
            if(!s.has("selection")) throw new PlanHttp.Failure("请先选择模型");
            return new LlmProvider.Choice(PlanHttp.field(s,"revision"),PlanHttp.field(s,"selection"));
        });
    }
    String revision() throws IOException { return vault.access(false,s -> PlanHttp.field(s,"revision")); }
    void select(String revision,String model) throws IOException {
        vault.access(false,s -> {
            if(!revision.equals(s.path("revision").asText()) || !permitted(s)) throw new PlanHttp.Failure("授权已改变");
            s.put("selection",model); return null;
        });
    }
    /** 先尝试官方吊销，再清除本机令牌；远端不确定性由状态明确展示。 */
    synchronized void logout(boolean forget) throws IOException {
        end();
        notice=vault.access(false,s -> {
            boolean confirmed=false;
            if(s.has("refresh_token")) try {
                var config=http.json(HttpRequest.newBuilder(issuer.resolve("/.well-known/openid-configuration")));
                URI endpoint=URI.create(PlanHttp.field(config,"revocation_endpoint"));
                if(!endpoint.isAbsolute() || !issuer.getAuthority().equals(endpoint.getAuthority())
                        || !issuer.getScheme().equals(endpoint.getScheme())) throw new IOException();
                http.read(PlanHttp.postForm(endpoint,Map.of("token",PlanHttp.field(s,"refresh_token"),
                        "token_type_hint","refresh_token","client_id",PlanHttp.field(s,"client"))),15,65536,in->in.readAllBytes());
                confirmed=true;
            } catch(IOException | IllegalArgumentException ignored) { /* 即使网络失败，也清除本机凭据并告知用户。 */ }
            s.remove(List.of("id_token","access_token","refresh_token","scope","expiry","selection"));
            if(forget) s.remove(List.of("client","subject"));
            if(s.has("host")) s.put("revision",random());
            return confirmed ? "已退出，远端撤销已确认" : "本地已断开，远端撤销未确认";
        });
    }
    @Override public synchronized void close() { end(); timer.shutdownNow(); }
}
