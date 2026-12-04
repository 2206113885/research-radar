/* 官方接口固定回归。随机回环端口代替真实服务，注入响应仍须通过真实传输与身份校验。 */
package researchradar;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.RelationLookup.Platform.*;
import static researchradar.RelationLookup.State.*;

class RelationLookupTest {
    @TempDir Path directory;

    /** 限速拒绝留下目标和状态。下一次点击在冷却期内不再给该平台发送请求。 */
    @Test void recordsFailureAndHonorsCooldown() throws Exception {
        var calls=new AtomicInteger();
        var server=serve(e -> {
            calls.incrementAndGet();
            e.getResponseHeaders().set("Retry-After","180");
            ZenodoClientTest.reply(e,429,"{}");
        });
        try {
            var service=client(Map.of(CROSSREF,origin(server)),Duration.ofSeconds(2));
            var first=service.literature("title","code review");
            assertEquals(FAILED,first.state());
            assertEquals("HTTP 429",first.attempts().getFirst().status());
            assertTrue(first.attempts().getFirst().url().endsWith("query.title=code%20review"));
            assertTrue(service.literature("keywords","code").attempts().isEmpty());
            assertEquals(1,calls.get());
        } finally { server.stop(0); }
    }

    /** 数字重定向由本地重建。旧身份一致可核对，路径重用或外部 Location 返回冲突。 */
    @Test void verifiesRenamedGithubByNumericIdentity() throws Exception {
        var calls=new AtomicInteger();
        var server=serve(e -> {
            calls.incrementAndGet();
            var p=e.getRequestURI().getPath();
            if (p.equals("/repos/owner/renamed")) {
                e.getResponseHeaders().set("Location","http://127.0.0.1:" + e.getLocalAddress().getPort() + "/repositories/42");
                ZenodoClientTest.reply(e,301,"{}");
            } else if (p.equals("/repositories/42")) {
                ZenodoClientTest.reply(e,200,"{\"id\":42,\"full_name\":\"new/renamed\",\"private\":false}");
            } else {
                e.getResponseHeaders().set("Location","https://invalid.example/repositories/42");
                ZenodoClientTest.reply(e,301,"{}");
            }
        });
        try {
            var base=Map.of(GITHUB,origin(server));
            var id=RelationIdentity.parse("Owner/Renamed",RelationIdentity.Kind.GITHUB);
            var found=client(base,Duration.ofSeconds(11)).verify(id,"42",false).result();
            assertEquals(TARGET_FOUND,found.state()); assertEquals("42",found.works().getFirst().stableId());
            assertEquals("https://github.com/new/renamed",found.works().getFirst().url());
            assertEquals(CONFLICT,client(base,Duration.ofSeconds(11)).verify(id,"71",false).result().state());
            var wrong=RelationIdentity.parse("Owner/Wrong",RelationIdentity.Kind.GITHUB);
            assertEquals(CONFLICT,client(base,Duration.ofSeconds(3)).verify(wrong,null,false).result().state());
            assertEquals(5,calls.get());
        } finally { server.stop(0); }
    }

    /** DataCite 原文、方向和独立响应来源一并保留。HTTP 成功只找到身份。 */
    @Test void extractsOfficialRelatedIdentifiers() throws Exception {
        var server=serve(e -> ZenodoClientTest.reply(e,200,"""
                {"data":{"attributes":{"doi":"10.12345/BASE","relatedIdentifiers":[
                  {"relationType":"IsSupplementTo","relatedIdentifierType":"arXiv","relatedIdentifier":"2607.06065"},
                  {"relationType":"IsVersionOf","relatedIdentifierType":"DOI","relatedIdentifier":"10.12345/Concept"},
                  {"relationType":"Cites","relatedIdentifierType":"URL","relatedIdentifier":"https://invalid.example/abc"}
                ]}}}
                """));
        try {
            var service=client(Map.of(DATACITE,origin(server)),Duration.ofSeconds(3));
            var found=service.verify(RelationIdentity.parse("10.12345/base",null),null,true);
            assertEquals(TARGET_FOUND,found.result().state());
            assertEquals("IsSupplementTo",found.edges().getFirst().statement());
            assertEquals("10.12345/Concept",found.edges().get(1).raw());
            assertNull(found.edges().get(2).target());
            assertTrue(found.edges().getFirst().origin().field().endsWith("/relatedIdentifiers/0"));
        } finally { server.stop(0); }
    }

    /** 本机服务故意发来错误 DOI。200 也必须通过精确身份检查。 */
    @Test void checksCrossrefExactAndTopicCandidates() throws Exception {
        var server=serve(e -> ZenodoClientTest.reply(e,200,e.getRequestURI().getRawQuery()==null
                ? "{\"message\":{\"DOI\":\"10.12345/wrong\"}}"
                : "{\"message\":{\"items\":[{\"DOI\":\"10.12345/one\",\"title\":[\"Candidate\"]}]}}"));
        try {
            var lookup=client(Map.of(CROSSREF,origin(server)),Duration.ofSeconds(3));
            assertEquals(CONFLICT,lookup.literature("doi","10.12345/expected").state());
            var candidates=lookup.literature("title","Research radar");
            assertEquals(UNVERIFIED,candidates.state());
            assertEquals("TOPIC_CANDIDATE",candidates.works().getFirst().kind());
        } finally { server.stop(0); }
    }

    /** 测试仅可替换为显式回环地址。 */
    private RelationLookup client(Map<RelationLookup.Platform,URI> endpoints,Duration overall) {
        return new RelationLookup(Clock.systemUTC(),endpoints,directory.resolve("arxiv.lock"),Duration.ofSeconds(2),overall);
    }
    /** 把固定处理器放在根路径，使同一测试服务器能接收不同官方 API 路由。 */
    private static com.sun.net.httpserver.HttpServer serve(com.sun.net.httpserver.HttpHandler handler)
            throws java.io.IOException {
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",handler);
        server.start();
        return server;
    }
    private static URI origin(com.sun.net.httpserver.HttpServer server) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }
}
