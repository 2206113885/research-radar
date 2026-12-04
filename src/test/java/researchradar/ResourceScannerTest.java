/* 科研资源回归：真实回环 HTTP、固定 JSON、临时词表，不访问第三方或读取真实凭据。 */
package researchradar;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** 通过入口采集核对两种平台的访问边界、分页证据和有界退出。 */
class ResourceScannerTest {
    static final ScanWindow WINDOW = new ScanWindow(Instant.parse("2026-12-02T00:00:00.123Z"));
    private static final ResourceSource GH = ResourceSource.GITHUB_REPOSITORY, HF = ResourceSource.HF_DATASET;
    @TempDir Path dir;
    private HttpServer server;
    private final List<String> auth = new ArrayList<>();
    /** 服务器每例独占，所有请求完成后关闭。 */
    @BeforeEach void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.start();
    }
    @AfterEach void stop() { server.stop(0); }

    /** 合成元数据固定在同一窗口内；调用方只修改本例需要比较的字段。 */
    static ObjectNode record(ResourceSource source, int id) {
        var n = HistoryDatabase.JSON.createObjectNode();
        n.put("private",false);
        if (source == GH) {
            n.put("id",id).put("name","bench-"+id).put("full_name","fixture/bench-"+id)
                    .put("description","replication package").put("fork",false).put("archived",false)
                    .put("updated_at",WINDOW.end().toString()).put("created_at",WINDOW.start().toString())
                    .put("pushed_at",WINDOW.end().toString()).put("default_branch","main").put("stargazers_count",2);
            n.putArray("topics").add("bench");
        } else {
            n.put("id","fixture/bench-"+id).put("_id","fixture-"+id).put("author","fixture")
                    .put("createdAt",WINDOW.start().toString()).put("lastModified",WINDOW.end().toString())
                    .put("gated",false).put("disabled",false).put("sha","abc").put("downloads",17)
                    .put("description","<script>fixture</script>");
            n.putArray("tags").add("arxiv:2601.12345").add("bench");
        }
        return n;
    }
    /** 注册只接受一种固定路径的服务器，保存实际收到的合成凭据。 */
    private ResourceScanner.Run collect(ResourceSource source,String term,String token,HttpHandler handler) throws Exception {
        var path = source.endpoint.getPath();
        server.createContext(path,e -> { auth.add(e.getRequestHeaders().getFirst("Authorization")); handler.handle(e); });
        var words = dir.resolve(source.slug);
        Files.writeString(words,term);
        return new ResourceScanner(source,URI.create("http://127.0.0.1:"+server.getAddress().getPort()+path),
                token,words,Duration.ZERO).collect(UUID.randomUUID(),WINDOW);
    }

    /** 原字段、两条独立查询、时间边界和丢失精度的旧库推送均能逐项核对。 */
    @Test void githubWindowModesAndIncomplete() throws Exception {
        var old = record(GH,1).put("created_at",WINDOW.start().minusMillis(1).toString());
        var items = HistoryDatabase.JSON.createArrayNode().add(old).add(record(GH,2)).add(record(GH,3).put("fork",true))
                .add(record(GH,4).put("private",true)).add(record(GH,5).put("created_at","2001-01-01T00:00:00Z").put("pushed_at","2001-01-01T00:00:00Z"));
        var run = collect(GH,"bench",null,e -> ZenodoClientTest.reply(e,200,"{\"items\":"+items+",\"total_count\":1001,\"incomplete_results\":true}"));
        assertEquals("有限覆盖",run.outcome);
        assertEquals(2,run.hits.size()); assertEquals(4,run.excluded); assertEquals(2,run.matched);
        assertTrue(run.hits.get("1").matches().iterator().next().contains("近期推送"));
        assertTrue(run.requests.get(0).contains("created%3A")); assertTrue(run.requests.get(1).contains("pushed%3A"));
        assertTrue(run.limits.stream().anyMatch(s->s.contains("1000"))); assertTrue(auth.stream().allMatch(Objects::isNull));
    }

    /** 游标中的保留字符只编码一次；标签命中、卡片缺失、重复、受限资源分别计数。 */
    @Test void hubCursorAndAccess() throws Exception {
        var items = HistoryDatabase.JSON.createArrayNode().add(record(HF,1)).add(record(HF,2).put("private",true))
                .add(record(HF,3).put("gated","auto")).add(record(HF,4).put("disabled",true));
        var run = collect(HF,"tag:bench","hf-fixture",e -> {
            if (!e.getRequestURI().getRawQuery().contains("cursor=")) e.getResponseHeaders().add("Link",
                    "<http://127.0.0.1:"+server.getAddress().getPort()+"/api/datasets?cursor=a%2Bb>; rel=\"next\"");
            ZenodoClientTest.reply(e,200,items.toString());
        });
        assertEquals(2,run.pages.size()); assertEquals(6,run.excluded); assertEquals(2,run.matched);
        assertEquals(1,run.distinctMatched); assertEquals("有限覆盖",run.outcome); assertTrue(run.requests.get(1).contains("cursor=a%2Bb"));
        assertTrue(run.requests.get(0).startsWith("filter=bench&"));
        var r=run.hits.get("fixture/bench-1").record(); assertEquals("fixture-1",r.fields().get("_id").asText());
        assertFalse(r.fields().has("cardData")); assertEquals(List.of("Bearer hf-fixture","Bearer hf-fixture"),auth);
        assertFalse(HistoryDatabase.JSON.writeValueAsString(run).contains("hf-fixture"));
    }

    /** 另一来源没有收到 Hub 专属头；重定向即使指向同一测试服务器也不跟随。 */
    @Test void credentialsAndRedirect() throws Exception {
        var hf = collect(HF,"bench","fixture-hub",e->ZenodoClientTest.reply(e,200,"[]"));
        var gh = collect(GH,"bench","fixture-github",e->{
            e.getResponseHeaders().add("Location","/api/datasets");
            ZenodoClientTest.reply(e,302,"ignored");
        });
        assertEquals("完成",hf.outcome); assertTrue(gh.reason.contains("302"));
        assertEquals(List.of("Bearer fixture-hub","Bearer fixture-github"),auth);
    }

    /** 跨站、降级、凭据、路径转义和页号跳跃均在第二次请求之前拦截。 */
    @Test void rejectsUntrustedLinks() throws Exception {
        var q = GH.queries(List.of("bench"),WINDOW).getFirst();
        try(var http = new ResourceHttp(GH,GH.endpoint,null,Duration.ZERO)) {
            for(String url:List.of("https://elsewhere.test/search/repositories?page=2","http://api.github.com/search/repositories?page=2",
                    "https://t@api.github.com/search/repositories?page=2","https://api.github.com/search/%2Frepositories?page=2",
                    GH.endpoint+"?page=4")) {
                var headers = java.net.http.HttpHeaders.of(Map.of("Link",List.of("<"+url+">; rel=\"next\"")),(k,v)->true);
                assertThrows(IOException.class,()->http.next(headers,q,1));
            }
        }
    }

    /** 第一次 429 遵守 Retry-After，第二页总数变化需保留；第二个查询有独立页号。 */
    @Test void githubRetryAndPagination() throws Exception {
        var run = collect(GH,"bench",null,e -> {
            if (auth.size()==1) {
                e.getResponseHeaders().add("Retry-After","0");
                ZenodoClientTest.reply(e,429,"{}"); return;
            }
            boolean first=auth.size()==2;
            if (first) e.getResponseHeaders().add("Link","<http://127.0.0.1:"+server.getAddress().getPort()+GH.endpoint.getPath()+"?page=2>; rel=\"next\"");
            ZenodoClientTest.reply(e,200,"{\"incomplete_results\":false,\"items\":[],\"total_count\":"+(first?2:0)+"}");
        });
        assertEquals(4,run.requests.size()); assertEquals(3,run.pages.size()); assertEquals(run.requests.get(0),run.requests.get(1));
        assertTrue(run.limits.contains("分页期间平台总数漂移"));
    }

    /** 配额恢复时刻超过总预算，立刻结束；不得向另一账号或来源转移。 */
    @Test void rateWaitOverBudget() throws Exception {
        var run = collect(GH,"bench",null,e->{
            e.getResponseHeaders().add("X-RateLimit-Remaining","0");
            e.getResponseHeaders().add("X-RateLimit-Reset",String.valueOf(Instant.now().plusSeconds(3600).getEpochSecond()));
            ZenodoClientTest.reply(e,403,"{}");
        });
        assertTrue(run.reason.contains("等待超过")); assertEquals(1,auth.size()); assertTrue(run.hits.isEmpty());
        var hub = collect(HF,"bench",null,e -> {e.getResponseHeaders().add("RateLimit","\"api\";r=0;t=299");
            ZenodoClientTest.reply(e,429,"{}");});
        assertTrue(hub.reason.contains("等待超过")); assertEquals(2,auth.size());
    }

    /** 前页已命中，后页失败只留下运行证据，部分资源不能提交。 */
    @Test void discardsPartialHits() throws Exception {
        var run=collect(HF,"bench",null,e->{
            if(auth.size()==1) {
                e.getResponseHeaders().add("Link","<http://127.0.0.1:"+server.getAddress().getPort()+"/api/datasets?cursor=x>; rel=\"next\"");
                ZenodoClientTest.reply(e,200,"["+record(HF,1)+"]");
            } else ZenodoClientTest.reply(e,503,"private error text");
        });
        assertTrue(run.hits.isEmpty()); assertEquals(1,run.distinctMatched); assertEquals(1,run.pages.size());
        assertEquals("失败",run.outcome); assertFalse(run.reason.contains("private"));
    }

    /** 查询注入和超预算词表在发出请求之前失败。 */
    @Test void boundedQueries() {
        var tag=HF.queries(List.of("tag:task_categories:text-generation"),WINDOW).getFirst();
        assertTrue(tag.parameters().startsWith("filter=task_categories%3Atext-generation&"));
        assertThrows(IllegalArgumentException.class,()->GH.queries(List.of("word is:private"),WINDOW));
        assertThrows(IllegalArgumentException.class,()->HF.queries(Collections.nCopies(9,"a"),WINDOW));
    }

    /** 服务端阻塞响应头或已开始的分块正文；用短预算和较宽调度余量核对实际返回时间。 */
    @ParameterizedTest @ValueSource(booleans={false,true})
    void boundsFullResponse(boolean headersSent) throws Exception {
        var release = new java.util.concurrent.CountDownLatch(1);
        var endpoint = URI.create("http://127.0.0.1:"+server.getAddress().getPort()+"/api/datasets");
        server.createContext(endpoint.getPath(), e -> {
            try (e) {
                if (headersSent) {
                    e.getResponseHeaders().add("Content-Type","application/json");
                    e.sendResponseHeaders(200,0);
                    e.getResponseBody().write('[');
                    e.getResponseBody().flush();
                }
                try { release.await(4,java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
        });
        long started = System.nanoTime();
        try (var http = new ResourceHttp(HF,endpoint,null,Duration.ZERO,Duration.ofMillis(300),Duration.ofSeconds(2))) {
            var run = new ResourceScanner.Run(UUID.randomUUID(),HF,WINDOW);
            var failure = assertThrows(IOException.class,()->http.get("search=bench",run));
            assertTrue(failure.getMessage().contains("超时"),failure::getMessage);
        } finally { release.countDown(); }
        assertTrue(Duration.ofNanos(System.nanoTime()-started).compareTo(Duration.ofSeconds(2))<0);
    }

    /** 即使服务端声明 200，大于 4 MiB 的正文仍在进入 JSON 解析前终止。 */
    @Test void capsBodyBytes() throws Exception {
        var run = collect(HF,"bench",null,e->ZenodoClientTest.reply(e,200," ".repeat(4*1024*1024+1)));
        assertEquals("失败",run.outcome);
        assertTrue(run.reason.contains("4 MiB"),()->run.reason);
        assertTrue(run.pages.isEmpty());
    }

    /** 供浏览器场景发送十二条合成数据集；卡片 HTML 保持原始文本。 */
    static void browserHub(HttpExchange exchange) throws IOException {
        var array=HistoryDatabase.JSON.createArrayNode();
        for(int i=1;i<=12;i++) {
            var r=record(HF,i);
            r.putObject("cardData").put("license","mit").put("notes","<script>fixture</script>");
            array.add(r);
        }
        ZenodoClientTest.reply(exchange,200,array.toString());
    }
}
