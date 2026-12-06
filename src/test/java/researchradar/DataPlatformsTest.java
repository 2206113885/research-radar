/* 文件获取固定回归：仅用随机 IPv4 回环端口，验证各平台身份、版本、覆盖与缓存。 */
package researchradar;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 合成端点响应由真实 HTTP 客户端读取，下载验证以实际字节为准。 */
class DataPlatformsTest {
    static final String COMMIT="a".repeat(40), TREE="b".repeat(40), OLD="c".repeat(40);
    static final Clock CLOCK=Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"),ZoneOffset.UTC);
    @TempDir Path directory;
    private HttpServer server;
    private URI host;
    private DataPlatforms platforms;

    @BeforeEach void bind() throws IOException {
        server=HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),0);
        server.start();
        host=URI.create("http://127.0.0.1:"+server.getAddress().getPort());
        platforms=new DataPlatforms(CLOCK,host,host,host,host);
    }
    @AfterEach void close() { server.stop(0); platforms.close(); }

    /** 数字 ID 核对后固定 commit 与 tree。Git 模式控制普通下载资格。 */
    @Test void githubPinsCommitAndMarksIncompleteFiles() throws Exception {
        String blob=git("x\n1\n");
        github("""
                {"path":"table.csv","mode":"100644","type":"blob","sha":"%s","size":4},
                {"path":"shortcut.csv","mode":"120000","type":"blob","sha":"%s","size":4},
                {"path":"sub.csv","mode":"160000","type":"commit","sha":"%s"}
                """.formatted(blob,blob,COMMIT),true);
        var inventory=platforms.inventory(gitTarget("42"));
        assertEquals(COMMIT,inventory.revision());
        assertEquals("MIT",inventory.license());
        assertEquals(3,inventory.evidence().size());
        assertTrue(inventory.limits().stream().anyMatch(limit -> limit.contains("截断")));
        assertTrue(inventory.files().getFirst().downloadable());
        assertEquals("symlink",inventory.files().get(1).type());
        assertEquals("submodule",inventory.files().get(2).type());
        assertFalse(inventory.files().get(1).downloadable());
    }

    @Test void githubIdentityMismatchStopsBeforeTree() throws Exception {
        server.createContext("/repositories/42",ex -> reply(ex,200,"{\"id\":43,\"private\":false}"));
        var inventory=platforms.inventory(gitTarget("42"));
        assertEquals(1,inventory.evidence().size());
        assertTrue(inventory.files().isEmpty());
        assertTrue(inventory.limits().getFirst().contains("身份"));
    }

    @Test void hubPinsObservedRevisionAndFollowsOnlyValidatedCursor() throws Exception {
        String root="/api/datasets/author/table";
        server.createContext(root,ex -> reply(ex,200,hub(COMMIT,false)));
        server.createContext(root+"/revision/"+OLD,ex -> reply(ex,200,hub(OLD,false)));
        String tree=root+"/tree/"+OLD;
        server.createContext(tree,ex -> {
            boolean paginated=ex.getRequestURI().getQuery().contains("cursor");
            if (!paginated) ex.getResponseHeaders().add("Link","<"+host+tree
                    +"?expand=false&recursive=true&limit=1000&cursor=eHl6%3D>; rel=\"next\"");
            reply(ex,200,paginated ? treeEntry("part2.jsonl",true):treeEntry("part1.jsonl",false));
        });
        var result=platforms.inventory(new DataPlatforms.Target(DataPlatforms.HUB,"hub-id","author/table",OLD,""));
        assertEquals(OLD,result.revision());
        assertEquals(2,result.files().size());
        assertEquals("sha256:"+"d".repeat(64),result.files().get(1).checksum());
        assertEquals(4,result.evidence().size());
        assertEquals(1,result.evidence().get(2).links().size());
        assertFalse(result.files().getFirst().downloadable());
    }

    @Test void hubRejectsForeignOrReplayedPagination() throws Exception {
        String root="/api/datasets/author/table";
        server.createContext(root,ex -> reply(ex,200,hub(COMMIT,false)));
        String tree=root+"/tree/"+COMMIT;
        server.createContext(tree,ex -> {
            ex.getResponseHeaders().add("Link","<http://127.0.0.1:1"+tree+"?cursor=unsafe>; rel=next");
            reply(ex,200,treeEntry("first.jsonl",false));
        });
        var result=platforms.inventory(new DataPlatforms.Target(DataPlatforms.HUB,"hub-id","author/table",COMMIT,""));
        assertEquals(1,result.files().size());
        assertEquals(2,result.evidence().size());
        assertTrue(result.limits().getFirst().contains("未完整"));
        assertThrows(IOException.class,() -> DataPlatforms.nextCursor(
                java.net.http.HttpHeaders.of(Map.of("Link",List.of("<"+host+"/unrelated?cursor=a>; rel=next")),(a,b)->true),
                host.resolve(tree),"recursive=true&expand=false"));
    }

    @Test void zenodoSeparatesVersionAndConceptDoi() throws Exception {
        server.createContext("/api/records/11",ex -> reply(ex,200,"""
                {"id":11,"doi":"10.5281/zenodo.11","conceptdoi":"10.5281/zenodo.10",
                "metadata":{"access_right":"open","license":{"id":"cc-by-4.0"},"version":"v2"},
                "files":[{"key":"metrics.csv","size":17,"checksum":"md5:original"}]}
                """));
        var record=new DataPlatforms.Target(DataPlatforms.ZENODO,"11","","","10.5281/zenodo.11");
        assertEquals(record,HistoryDatabase.JSON.readValue("""
                {"platform":"Zenodo","id":"11","path":"","revision":"","doi":"10.5281/zenodo.11"}
                """,DataPlatforms.Target.class));
        var result=platforms.inventory(record);
        assertTrue(result.revision().contains("v2"));
        assertEquals("cc-by-4.0",result.license());
        assertEquals("md5:original",result.files().getFirst().checksum());
        assertEquals("csv",result.files().getFirst().format());
        assertTrue(platforms.inventory(new DataPlatforms.Target(DataPlatforms.ZENODO,"11","","",
                "10.5281/zenodo.10")).files().isEmpty());
        var fixed=platforms.inventory(new DataPlatforms.Target(DataPlatforms.ZENODO,"11","","","10.5281/zenodo.11","0:0","v2"));
        assertEquals(fixed.target(),HistoryDatabase.JSON.readValue(
                HistoryDatabase.JSON.writeValueAsString(fixed.target()),DataPlatforms.Target.class));
        assertEquals(1,fixed.files().size());
        assertTrue(fixed.limits().stream().anyMatch(limit->limit.contains("采集当日")));
        var wrong=platforms.inventory(new DataPlatforms.Target(DataPlatforms.ZENODO,"11","","","10.5281/zenodo.11","0:0","v1"));
        assertEquals("",wrong.revision());
        assertTrue(wrong.files().isEmpty());
        assertTrue(wrong.limits().stream().anyMatch(limit->limit.contains("版本标签")));
        assertEquals(200,wrong.evidence().getFirst().httpStatus());
    }

    /** DataCite 只核对选定 DOI 的元数据版本。查到了版本也没有可绑定的文件。 */
    @Test void fixedDataCiteChecksDoiAndVersionWithoutProducingFileProof() throws Exception {
        server.createContext("/dois/10.1234/abc",ex->reply(ex,200,"""
                {"data":{"id":"10.1234/abc","attributes":{"doi":"10.1234/ABC","version":"v1"}}}
                """));
        var target=new DataPlatforms.Target(DataPlatforms.DATACITE,"10.1234/ABC","","","10.1234/ABC","1:2","v1");
        var result=platforms.inventory(target);
        assertEquals(200,result.evidence().getFirst().httpStatus());
        assertTrue(result.files().isEmpty());
        assertEquals("",result.revision());
        assertTrue(result.limits().stream().anyMatch(limit->limit.contains("已核对")));
        var mismatch=platforms.inventory(new DataPlatforms.Target(
                DataPlatforms.DATACITE,target.id(),"","",target.doi(),"1:2","v2"));
        assertTrue(mismatch.limits().stream().anyMatch(limit->limit.contains("不一致")));
        assertTrue(mismatch.files().isEmpty());
    }

    @Test void viewerRetainsPartialPendingAndFailureAndBlocksGatedAccess() throws Exception {
        server.createContext("/api/datasets/author/table",ex -> reply(ex,200,hub(COMMIT,false)));
        server.createContext("/api/datasets/author/gated",ex -> reply(ex,200,hub(COMMIT,true).replace("author/table","author/gated")));
        server.createContext("/splits",ex -> reply(ex,200,"{\"splits\":[],\"pending\":[{}],\"failed\":[]}"));
        server.createContext("/size",ex -> reply(ex,200,"{\"size\":{},\"partial\":true}"));
        server.createContext("/rows",ex -> reply(ex,200,"{\"features\":[],\"rows\":[],\"partial\":true}"));
        server.createContext("/statistics",ex -> reply(ex,422,"{\"error\":\"fixture\"}"));
        var target=new DataPlatforms.Target(DataPlatforms.HUB,"hub-id","author/table",OLD,"");
        var listing=platforms.inspectViewer(target,"","");
        assertTrue(listing.binding().contains("无法绑定"));
        assertTrue(listing.evidence().get(1).body().contains("pending"));
        assertTrue(listing.evidence().getLast().body().contains("partial"));
        var detail=platforms.inspectViewer(target,"config&safe","test");
        assertTrue(detail.evidence().get(1).uri().contains("config%26safe"));
        assertEquals(422,detail.evidence().getLast().httpStatus());
        var gated=platforms.inspectViewer(new DataPlatforms.Target(DataPlatforms.HUB,"hub-id","author/gated",OLD,""),"","");
        assertEquals(1,gated.evidence().size());
        assertTrue(gated.limits().getFirst().contains("访问状态"));
    }

    @Test void downloadedBytesMatchExactBlobAndCacheRejectsTampering() throws Exception {
        String bytes="x\n1\n";
        String sha=git(bytes);
        github(file(sha,bytes.length()),false);
        server.createContext("/repos/owner/table/git/blobs/"+sha,ex -> {
            assertEquals("application/vnd.github.raw+json",ex.getRequestHeaders().getFirst("Accept"));
            reply(ex,200,bytes);
        });
        var inventory=platforms.inventory(gitTarget("42"));
        var storage=new DataFiles(directory.resolve("vault"));
        var stored=storage.acquire(platforms,inventory,inventory.files().getFirst(),null);
        assertTrue(stored.verification().contains("git-sha1"));
        assertEquals(COMMIT,stored.revision());
        assertEquals(1,storage.profile(stored).path("rows").asInt());
        Files.writeString(directory.resolve("vault/cache").resolve(stored.sha256()),"x\n9\n");
        assertThrows(IOException.class,() -> storage.profile(stored));
        assertClean();
    }

    @Test void tooMuchDataWrongHashRedirectAndLfsNeverPublish() throws Exception {
        String expected="x\n1\n";
        String sha=git(expected);
        String pointer="version https://git-lfs.github.com/spec/v1\n";
        String lfs=git(pointer);
        github(file(sha,4)+","+file(lfs,pointer.length()).replace("table.csv","pointer.csv"),false);
        var payload=new java.util.concurrent.atomic.AtomicReference<>("too much data");
        var status=new java.util.concurrent.atomic.AtomicInteger(200);
        server.createContext("/repos/owner/table/git/blobs/"+sha,ex -> {
            if (status.get()==302) ex.getResponseHeaders().add("Location",host+"/must-not-visit");
            reply(ex,status.get(),payload.get());
        });
        server.createContext("/repos/owner/table/git/blobs/"+lfs,ex -> reply(ex,200,pointer));
        var visits=new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/must-not-visit",ex -> { visits.incrementAndGet(); reply(ex,200,expected); });
        var inventory=platforms.inventory(gitTarget("42"));
        var storage=new DataFiles(directory.resolve("vault"));
        assertThrows(IOException.class,() -> storage.acquire(platforms,inventory,inventory.files().getFirst(),null));
        payload.set("x\n3\n");
        assertThrows(IOException.class,() -> storage.acquire(platforms,inventory,inventory.files().getFirst(),null));
        status.set(302); payload.set("");
        assertThrows(IOException.class,() -> storage.acquire(platforms,inventory,inventory.files().getFirst(),null));
        assertThrows(IOException.class,() -> storage.acquire(platforms,inventory,inventory.files().getLast(),null));
        assertEquals(0,visits.get());
        try (var cache=Files.list(directory.resolve("vault/cache"))) { assertEquals(0,cache.count()); }
        assertClean();
    }

    @Test void interruptionCancelsTransferAndRemovesTemporaryFile() throws Exception {
        String sha=git("x\n1\n");
        github(file(sha,4),false);
        var started=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        server.createContext("/repos/owner/table/git/blobs/"+sha,ex -> {
            ex.sendResponseHeaders(200,4);
            try (ex; var output=ex.getResponseBody()) {
                output.write('x'); output.flush(); started.countDown();
                try { release.await(5,TimeUnit.SECONDS); }
                catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
            }
        });
        var inventory=platforms.inventory(gitTarget("42"));
        var storage=new DataFiles(directory.resolve("vault"));
        var completed=new CompletableFuture<Boolean>();
        var worker=new Thread(() -> {
            try { storage.acquire(platforms,inventory,inventory.files().getFirst(),null); completed.complete(false); }
            catch (IOException problem) { completed.complete(Thread.currentThread().isInterrupted()); }
        });
        worker.start();
        try {
            assertTrue(started.await(4,TimeUnit.SECONDS));
            worker.interrupt();
            assertTrue(completed.get(4,TimeUnit.SECONDS));
            assertClean();
        } finally { release.countDown(); worker.join(5000); }
    }

    @Test void directoryDoesNotAcceptTraversalSymlinksHardlinksOrOversize() throws Exception {
        Path root=Files.createDirectory(directory.resolve("vault"),dirMode());
        Path imports=Files.createDirectory(root.resolve("import"),dirMode());
        Path outside=Files.writeString(directory.resolve("outside.csv"),"id\n1\n");
        Files.createSymbolicLink(imports.resolve("alias.csv"),outside);
        Files.createLink(imports.resolve("hard.csv"),outside);
        try (var large=new RandomAccessFile(imports.resolve("huge.csv").toFile(),"rw")) {
            large.setLength(DataFiles.MAX_BYTES+1);
        }
        var storage=new DataFiles(root);
        assertEquals(List.of("huge.csv"),storage.choices().stream().map(DataFiles.ImportChoice::name).toList());
        for (String name:List.of("../outside.csv","alias.csv","hard.csv","huge.csv"))
            assertThrows(IOException.class,() -> storage.acquire(platforms,null,null,name));
        assertClean();
    }

    private static java.nio.file.attribute.FileAttribute<Set<java.nio.file.attribute.PosixFilePermission>> dirMode() {
        return PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"));
    }
    private void assertClean() throws IOException {
        try (var files=Files.list(directory.resolve("vault"))) {
            assertTrue(files.noneMatch(path -> path.getFileName().toString().matches("(incoming|profile)-.*")));
        }
    }
    private void github(String rows,boolean truncated) {
        server.createContext("/repositories/42",ex -> reply(ex,200,
                "{\"id\":42,\"private\":false,\"full_name\":\"owner/table\",\"default_branch\":\"main\",\"license\":{\"spdx_id\":\"MIT\"}}"));
        server.createContext("/repos/owner/table/commits/main",ex -> reply(ex,200,
                "{\"sha\":\""+COMMIT+"\",\"commit\":{\"tree\":{\"sha\":\""+TREE+"\"}}}"));
        server.createContext("/repos/owner/table/git/trees/"+TREE,ex -> reply(ex,200,
                "{\"sha\":\""+TREE+"\",\"truncated\":"+truncated+",\"tree\":["+rows+"]}"));
    }
    private static DataPlatforms.Target gitTarget(String id) {
        return new DataPlatforms.Target(DataPlatforms.GITHUB,id,"owner/old-table","","");
    }
    private static String file(String sha,int size) {
        return "{\"path\":\"table.csv\",\"type\":\"blob\",\"mode\":\"100644\",\"sha\":\""+sha+"\",\"size\":"+size+"}";
    }
    private static String git(String value) {
        byte[] body=value.getBytes(StandardCharsets.UTF_8);
        var digest=DataFiles.digest("SHA-1");
        digest.update(("blob "+body.length+"\0").getBytes(StandardCharsets.US_ASCII));
        return HexFormat.of().formatHex(digest.digest(body));
    }
    private static String hub(String sha,boolean gated) {
        return "{\"_id\":\"hub-id\",\"id\":\"author/table\",\"private\":false,\"gated\":"+gated
                +",\"sha\":\""+sha+"\",\"cardData\":{\"license\":\"mit\"}}";
    }
    private static String treeEntry(String name,boolean lfs) {
        return "[{\"path\":\""+name+"\",\"type\":\"file\",\"oid\":\""+TREE+"\",\"size\":17"
                +(lfs?",\"lfs\":{\"oid\":\""+"d".repeat(64)+"\"}":"")+"}]";
    }
    private static void reply(HttpExchange exchange,int code,String value) throws IOException {
        byte[] payload=value.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type","application/json");
        exchange.sendResponseHeaders(code,payload.length);
        try (exchange; var output=exchange.getResponseBody()) { output.write(payload); }
    }
}
