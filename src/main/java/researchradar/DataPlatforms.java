/* 文件清单与 Viewer 官方适配器。按库内身份构造请求，用响应原文和实际接收方支持复核。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** 只访问固定 API。将可下载普通对象、仓库目录及平台统计分开表示。 */
final class DataPlatforms implements AutoCloseable {
    static final String GITHUB="GitHub", HUB="Hugging Face", ZENODO="Zenodo", DATACITE="DataCite";
    private static final int PAGE_LIMIT=4, ENTRY_LIMIT=2500, BODY_LIMIT=8*1024*1024;
    private static final String RAW_BLOB="application/vnd.github.raw+json";
    private final URI github,hub,zenodo,viewer,datacite;
    private final Clock clock;
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NEVER).build();

    /** 生产只使用公开平台的固定基址；回环装配器可注入固定测试地址。 */
    DataPlatforms(Clock clock) {
        this(clock,URI.create("https://api.github.com"),URI.create("https://huggingface.co"),
                URI.create("https://zenodo.org"),URI.create("https://datasets-server.huggingface.co"),
                URI.create("https://api.datacite.org"));
    }

    DataPlatforms(Clock clock,URI github,URI hub,URI zenodo,URI viewer) {
        this(clock,github,hub,zenodo,viewer,zenodo);
    }

    DataPlatforms(Clock clock,URI github,URI hub,URI zenodo,URI viewer,URI datacite) {
        this.clock=clock; this.github=github; this.hub=hub; this.zenodo=zenodo; this.viewer=viewer; this.datacite=datacite;
    }

    /** 快照键和版本标签来自数据库。早期清单缺少这两个字段，仍能按原业务身份读回。 */
    record Target(String platform,String id,String path,String revision,String doi,String snapshot,String versionLabel) {
        Target {
            snapshot=Objects.toString(snapshot,""); versionLabel=Objects.toString(versionLabel,"");
        }
        Target(String platform,String id,String path,String revision,String doi) { this(platform,id,path,revision,doi,"",""); }

        /** 模型 11 原清单的五个必需字段仍严格校验，只给新增的快照说明提供旧存档默认值。 */
        @com.fasterxml.jackson.annotation.JsonCreator(mode=com.fasterxml.jackson.annotation.JsonCreator.Mode.DELEGATING)
        static Target fromRecord(JsonNode value) throws IOException {
            for (String field:List.of("platform","id","path","revision","doi"))
                if (!value.path(field).isTextual()) throw new IOException("清单目标字段无效："+field);
            for (String field:List.of("snapshot","versionLabel"))
                if (value.hasNonNull(field)&&!value.path(field).isTextual()) throw new IOException("清单版本字段无效："+field);
            return new Target(value.path("platform").textValue(),value.path("id").textValue(),value.path("path").textValue(),
                    value.path("revision").textValue(),value.path("doi").textValue(),
                    value.path("snapshot").asText(""),value.path("versionLabel").asText(""));
        }
    }
    /** 校验值按平台原算法保留，空值表示未声明。 */
    record FileEntry(String path,String type,Long bytes,String objectSha,String checksum,boolean downloadable,String format) {
        FileEntry(String path,String type,Long bytes,String objectSha,String checksum,boolean downloadable) {
            this(path,type,bytes,objectSha,checksum,downloadable,Objects.toString(DataFiles.format(path),""));
        }
    }
    /** 成功与失败响应均保留时间和原文，解析后的树与原文分工。 */
    record Evidence(String uri,String fetchedAt,int httpStatus,String sha256,String body,List<String> links,String failure) {}
    record Manifest(Target target,String revision,String license,String fetchedAt,List<FileEntry> files,List<String> limits,
                    List<Evidence> evidence) {}
    record Viewer(String repository,String fetchedAt,String binding,String config,String split,List<Evidence> evidence,List<String> limits) {}

    /** 为每次查询保留实际范围；后页失败时保留可复核的前页。 */
    Manifest inventory(Target target) throws IOException {
        var batch=new Batch();
        var files=new LinkedHashMap<String,FileEntry>();
        var limits=new ArrayList<String>();
        String revision="",license="";
        try {
            switch (target.platform()) {
                case GITHUB -> {
                    require(target.id().matches("[1-9][0-9]{0,18}"));
                    var meta=batch.json(github,"/repositories/"+target.id());
                    require(meta.path("id").isIntegralNumber() && target.id().equals(meta.path("id").asText())
                            && explicitPublic(meta.path("private")));
                    String repo=repository(meta.path("full_name").asText());
                    String branch=meta.path("default_branch").asText();
                    require(!branch.isBlank() && branch.length()<256);
                    license=meta.path("license").path("spdx_id").asText("");
                    var head=batch.json(github,"/repos/"+repo+"/commits/"+encode(branch));
                    revision=sha(head.path("sha").asText());
                    String treeSha=sha(head.path("commit").path("tree").path("sha").asText());
                    var tree=batch.json(github,"/repos/"+repo+"/git/trees/"+treeSha+"?recursive=1");
                    require(treeSha.equals(tree.path("sha").asText()) && tree.path("truncated").isBoolean());
                    if (tree.path("truncated").asBoolean()) limits.add("Git Trees 标明截断，当前仅为部分仓库文件");
                    limits.add("Git 树不含子模块内容及 LFS 对象。普通 blob 下载时另检查 LFS 指针");
                    for (var item:array(tree.path("tree"))) {
                        if (full(files,limits)) break;
                        String type=switch (item.path("mode").asText()) {
                            case "040000" -> "directory";
                            case "120000" -> "symlink";
                            case "160000" -> "submodule";
                            case "100644","100755" -> "blob";
                            default -> "unknown";
                        };
                        String path=path(item.path("path").asText());
                        String object=sha(item.path("sha").asText());
                        Long size=bytes(item.path("size"));
                        boolean candidate=type.equals("blob") && "blob".equals(item.path("type").asText())
                                && size!=null && size<=DataFiles.MAX_BYTES && DataFiles.format(path)!=null;
                        add(files,new FileEntry(path,type,size,object,"git-sha1:"+object,candidate));
                    }
                }
                case HUB -> {
                    String repo=repository(target.path());
                    var meta=batch.json(hub,"/api/datasets/"+repo);
                    require(hubPublic(meta,target));
                    String current=sha(meta.path("sha").asText());
                    revision=target.revision().isEmpty() ? current : sha(target.revision());
                    String root="/api/datasets/"+repo;
                    if (!current.equals(revision)) {
                        meta=batch.json(hub,root+"/revision/"+revision);
                        require(hubPublic(meta,target) && revision.equals(meta.path("sha").asText()));
                    }
                    license=meta.path("cardData").path("license").asText("");
                    if (license.isEmpty() && meta.path("cardData").path("license").isArray())
                        license=meta.path("cardData").path("license").toString();
                    String tree=root+"/tree/"+revision;
                    String query="?recursive=true&expand=false&limit=1000";
                    String cursor="";
                    var seen=new HashSet<String>();
                    for (int page=0;page<PAGE_LIMIT;page++) {
                        var response=batch.get(hub,tree+query+(cursor.isEmpty()?"":"&cursor="+cursor));
                        for (var item:array(response.json())) {
                            if (full(files,limits)) break;
                            String name=path(item.path("path").asText());
                            String type=item.path("type").asText();
                            String oid=sha(item.path("oid").asText());
                            String lfs=item.path("lfs").path("oid").asText("");
                            if (!lfs.isEmpty()) require(lfs.matches("[0-9a-f]{64}"));
                            add(files,new FileEntry(name,lfs.isEmpty()?type:"lfs",bytes(item.path("size")),oid,
                                    lfs.isEmpty()?"git-sha1:"+oid:"sha256:"+lfs,false));
                        }
                        cursor=nextCursor(response.headers(),hub.resolve(tree),query.substring(1));
                        if (cursor.isEmpty() || files.size()>=ENTRY_LIMIT) break;
                        require(seen.add(cursor));
                        if (page==PAGE_LIMIT-1) limits.add("达到 Hub 文件树页预算，仍有下一页");
                    }
                    if (files.size()>=ENTRY_LIMIT && !cursor.isEmpty() && !limits.contains("达到文件条目预算"))
                        limits.add("达到文件条目预算");
                }
                case ZENODO -> {
                    require(target.id().matches("[1-9][0-9]{0,18}"));
                    var record=batch.json(zenodo,"/api/records/"+target.id());
                    String doi=record.path("doi").asText("");
                    if (!target.id().equals(record.path("id").asText()) || !DoiIdentity.same(target.doi(),doi)
                            || DoiIdentity.same(doi,record.path("conceptdoi").asText("")))
                        throw new PlatformIssue("平台记录号或版本 DOI 与所选快照不一致");
                    String label=record.path("metadata").path("version").asText("");
                    if (!target.snapshot().isEmpty() && !target.versionLabel().equals(label))
                        throw new PlatformIssue("平台版本标签与所选快照不一致，无法确认历史文件");
                    revision=datasetRevision(target.id(),doi,label);
                    license=record.path("metadata").path("license").path("id").asText("");
                    boolean open=record.path("metadata").path("access_right").asText().equals("open");
                    if (!open)
                        limits.add("记录未声明公开文件，文件清单可能受限");
                    if (!target.snapshot().isEmpty()) {
                        limits.add("文件清单为该记录当前公开响应，无法证明采集当日的文件字节");
                        if (!open || !record.path("files").isArray() || record.path("files").isEmpty()) {
                            limits.add("平台未提供可取得的历史文件条目");
                            break;
                        }
                    }
                    for (var item:array(record.path("files"))) {
                        if (full(files,limits)) break;
                        String path=path(item.path("key").asText());
                        add(files,new FileEntry(path,"file",bytes(item.path("size")),"",
                                item.path("checksum").asText(""),false));
                    }
                }
                case DATACITE -> {
                    limits.add("DataCite 提供 DOI 元数据，无法提供历史文件。手工导入的文件不自动绑定版本");
                    if (target.snapshot().isEmpty()) break;
                    var identity=RelationIdentity.parse(target.id(),RelationIdentity.Kind.DOI);
                    if (identity==null || !DoiIdentity.same(target.doi(),target.id()))
                        throw new PlatformIssue("快照缺少一致的 DataCite DOI");
                    String doiPath=Arrays.stream(identity.value().split("/")).map(DataPlatforms::encode)
                            .collect(java.util.stream.Collectors.joining("/"));
                    var data=batch.json(datacite,"/dois/"+doiPath).path("data");
                    var attributes=data.path("attributes");
                    if (!DoiIdentity.same(target.id(),data.path("id").asText(""))
                            || !DoiIdentity.same(target.doi(),attributes.path("doi").asText(""))
                            || !target.versionLabel().equals(attributes.path("version").asText("")))
                        throw new PlatformIssue("DataCite 返回的 DOI 或版本标签与所选快照不一致");
                    limits.add("已核对当前 DOI 元数据中的记录号与版本字段");
                }
                default -> throw new IOException("未知文件来源");
            }
        } catch (IOException failure) {
            if (Thread.currentThread().isInterrupted()) throw failure;
            limits.add("清单未完整取得："+diagnosis(failure));
        }
        return new Manifest(target,revision,license,clock.instant().toString(),
                List.copyOf(files.values()),List.copyOf(limits),List.copyOf(batch.evidence));
    }

    /** 数据集修订保留记录号、具体 DOI 和平台提供的版本标签。 */
    static String datasetRevision(String id,String doi,String label) {
        return id+" · "+doi+(label.isEmpty()?"":" · "+label);
    }

    /** 只查询开放 Dataset。第一次读取 splits 和 size，随后可选择其中一对查询样本和统计。 */
    Viewer inspectViewer(Target target,String config,String split) throws IOException {
        require(HUB.equals(target.platform()));
        var batch=new Batch();
        String repo=repository(target.path());
        var limits=new ArrayList<String>();
        try {
            var meta=batch.json(hub,"/api/datasets/"+repo);
            require(hubPublic(meta,target));
            String dataset="?dataset="+encode(repo);
            if (config.isEmpty() && split.isEmpty()) {
                viewerRequest(batch,"/splits"+dataset,limits);
                viewerRequest(batch,"/size"+dataset,limits);
            } else {
                require(!config.isBlank() && !split.isBlank() && config.length()<=160 && split.length()<=160);
                String selection=dataset+"&config="+encode(config)+"&split="+encode(split);
                viewerRequest(batch,"/rows"+selection+"&offset=0&length=10",limits);
                viewerRequest(batch,"/statistics"+selection,limits);
            }
        } catch (IOException failure) {
            if (Thread.currentThread().isInterrupted()) throw failure;
            limits.add(diagnosis(failure));
        }
        return new Viewer(repo,clock.instant().toString(),"Viewer 依据当前平台缓存，无法绑定仓库 revision",
                config,split,List.copyOf(batch.evidence),List.copyOf(limits));
    }

    /** 一个端点暂不可用时仍保存另一端点的真实响应和具体诊断。 */
    private void viewerRequest(Batch batch,String path,List<String> limits) throws IOException {
        try { batch.get(viewer,path); }
        catch (IOException failure) {
            if (Thread.currentThread().isInterrupted()) throw failure;
            limits.add(diagnosis(failure));
        }
    }

    /** 下载仅使用固定 Git blob 端点与已保存的 SHA。对象字节校验在缓存发布前进行。 */
    String download(Manifest manifest,FileEntry file,Path target) throws IOException {
        require(GITHUB.equals(manifest.target().platform()) && file.downloadable() && file.bytes()!=null
                && !manifest.revision().isEmpty());
        var proof=manifest.evidence().getFirst();
        var meta=HistoryDatabase.JSON.readTree(proof.body());
        require(manifest.target().id().equals(meta.path("id").asText()));
        String repo=repository(meta.path("full_name").asText());
        try (var stream=Files.newOutputStream(target,StandardOpenOption.TRUNCATE_EXISTING)) {
            var response=fetch(github.resolve("/repos/"+repo+"/git/blobs/"+sha(file.objectSha())),RAW_BLOB,
                    stream,file.bytes(),Duration.ofSeconds(30));
            if (response.statusCode()!=200) throw new PlatformIssue("下载 HTTP "+response.statusCode());
            return response.uri().toASCIIString();
        }
    }

    /** 仅采用同一树路径的唯一游标。忽略远端 URL 中除固定选项和游标以外的全部请求可能性。 */
    static String nextCursor(HttpHeaders headers,URI path,String flags) throws IOException {
        String cursor="";
        for (String line:headers.allValues("Link")) for (String link:line.split(",(?=\\s*<)")) {
            var match=java.util.regex.Pattern.compile("^\\s*<([^<>]+)>\\s*;\\s*rel=\"?next\"?\\s*$").matcher(link);
            if (!match.matches()) {
                if (link.contains("rel=\"next\"") || link.contains("rel=next")) throw new PlatformIssue("下一页证据格式无效");
                continue;
            }
            URI next;
            try { next=path.resolve(match.group(1)); }
            catch (IllegalArgumentException invalid) { throw new PlatformIssue("下一页地址无效"); }
            require(cursor.isEmpty() && Objects.equals(path.getScheme(),next.getScheme())
                    && Objects.equals(path.getRawAuthority(),next.getRawAuthority())
                    && path.getRawPath().equals(next.getRawPath()) && next.getRawFragment()==null && next.getRawQuery()!=null);
            var entries=new HashSet<>(Arrays.asList(flags.split("&")));
            for (String pair:next.getRawQuery().split("&")) {
                if (pair.startsWith("cursor=")) {
                    require(cursor.isEmpty());
                    cursor=pair.substring(7);
                    require(cursor.matches("(?:[A-Za-z0-9_~+=.-]|%[0-9A-Fa-f]{2}){1,2048}"));
                } else require(entries.remove(pair));
            }
            require(!cursor.isEmpty());
        }
        return cursor;
    }

    /** 一个批次限制完整响应时间和响应原文合计字节数。 */
    private final class Batch {
        private final List<Evidence> evidence=new ArrayList<>();
        private final long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(45);
        private int remaining=BODY_LIMIT;

        JsonNode json(URI endpoint,String resource) throws IOException {
            var result=get(endpoint,resource);
            if (result.status()!=200) throw new PlatformIssue("HTTP "+result.status());
            return result.json();
        }

        Page get(URI endpoint,String resource) throws IOException {
            URI uri=endpoint.resolve(resource);
            long nanos=deadline-System.nanoTime();
            if (nanos<=0 || remaining<=0) throw new PlatformIssue("超过清单时间或证据字节预算");
            var output=new ByteArrayOutputStream();
            try {
                var response=fetch(uri,"application/json",output,remaining,
                        Duration.ofNanos(Math.min(nanos, TimeUnit.SECONDS.toNanos(12))));
                byte[] bytes=output.toByteArray();
                remaining-=bytes.length;
                String body=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                evidence.add(new Evidence(uri.toASCIIString(),clock.instant().toString(),response.statusCode(),
                        HexFormat.of().formatHex(DataFiles.digest("SHA-256").digest(bytes)),body,
                        response.headers().allValues("Link"),""));
                return new Page(response.statusCode(),response.headers(),body);
            } catch (IOException failure) {
                remaining-=output.size();
                evidence.add(new Evidence(uri.toASCIIString(),clock.instant().toString(),0,"","",List.of(),diagnosis(failure)));
                throw failure;
            }
        }
    }

    private record Page(int status,HttpHeaders headers,String body) {
        JsonNode json() throws IOException {
            var node=HistoryDatabase.JSON.readTree(body);
            require(node!=null && !node.isMissingNode());
            return node;
        }
    }

    /** 从订阅层限制解码前字节数；连接或正文超时都取消请求，且不跟随重定向。 */
    private HttpResponse<Void> fetch(URI uri,String accept,OutputStream stream,long max,Duration timeout) throws IOException {
        var request=HttpRequest.newBuilder(uri).GET().timeout(timeout).header("Accept",accept)
                .header("User-Agent",MetadataHttpClient.USER_AGENT).build();
        var sink=new Body(stream,max);
        var pending=client.sendAsync(request,info -> sink);
        try { return pending.get(timeout.toNanos(),TimeUnit.NANOSECONDS); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("平台请求已中断",interrupted);
        } catch (TimeoutException timeoutError) {
            throw new PlatformIssue("等待完整平台响应超时");
        } catch (ExecutionException error) {
            if (error.getCause() instanceof PlatformIssue issue) throw issue;
            throw new PlatformIssue("平台传输或响应字节预算失败");
        } finally {
            sink.stop();
            pending.cancel(true);
        }
    }

    /** 响应分片顺序写入。锁保证停用后不会再写入已关闭或已清理的临时文件。 */
    private static final class Body implements HttpResponse.BodySubscriber<Void> {
        private final CompletableFuture<Void> result=new CompletableFuture<>();
        private final OutputStream target;
        private long left;
        private Flow.Subscription subscription;
        private boolean stopped;

        Body(OutputStream target,long limit) { this.target=target; this.left=limit; }

        @Override public CompletionStage<Void> getBody() { return result; }
        @Override public synchronized void onSubscribe(Flow.Subscription next) {
            subscription=next;
            if (stopped) next.cancel(); else next.request(1);
        }
        @Override public synchronized void onNext(List<ByteBuffer> buffers) {
            if (stopped) return;
            try {
                var scratch=new byte[8192];
                for (var buffer:buffers) {
                    if (buffer.remaining()>left) throw new PlatformIssue("平台响应超过字节预算");
                    left-=buffer.remaining();
                    while (buffer.hasRemaining()) {
                        int length=Math.min(buffer.remaining(),scratch.length);
                        buffer.get(scratch,0,length);
                        target.write(scratch,0,length);
                    }
                }
                subscription.request(1);
            } catch (IOException failure) { result.completeExceptionally(failure); stop(); }
        }
        @Override public void onError(Throwable failure) { result.completeExceptionally(failure); }
        @Override public void onComplete() { result.complete(null); }

        synchronized void stop() {
            stopped=true;
            if (subscription!=null && !result.isDone()) subscription.cancel();
            else if (subscription!=null && result.isCompletedExceptionally()) subscription.cancel();
        }
    }

    /** 精确核对公开访问与保存在扫描记录中的 Hub 内部身份。 */
    private static boolean hubPublic(JsonNode meta,Target target) {
        var gated=meta.path("gated");
        return target.path().equals(meta.path("id").asText()) && !target.id().isEmpty()
                && target.id().equals(meta.path("_id").asText()) && explicitPublic(meta.path("private"))
                && explicitPublic(gated) && !meta.path("disabled").asBoolean();
    }

    private static boolean explicitPublic(JsonNode value) { return value.isBoolean() && !value.asBoolean(); }
    private static String encode(String raw) { return MetadataHttpClient.encodeParameter(raw); }
    private static String repository(String value) throws IOException {
        require(value.matches("[a-zA-Z0-9_-][a-zA-Z0-9_.-]{0,95}/[a-zA-Z0-9_-][a-zA-Z0-9_.-]{0,95}"));
        return value;
    }
    private static String sha(String value) throws IOException { require(value.matches("[0-9a-f]{40}")); return value; }
    private static Iterable<JsonNode> array(JsonNode value) throws IOException { require(value.isArray()); return value; }
    private static Long bytes(JsonNode value) throws IOException {
        if (value.isMissingNode() || value.isNull()) return null;
        require(value.isIntegralNumber() && value.canConvertToLong() && value.longValue()>=0);
        return value.longValue();
    }
    private static String path(String value) throws IOException {
        require(!value.isBlank() && value.length()<=1024 && value.indexOf('\\')<0
                && value.codePoints().noneMatch(Character::isISOControl));
        for (String segment:value.split("/",-1))
            require(!segment.isEmpty() && !segment.equals(".") && !segment.equals(".."));
        return value;
    }
    private static void add(Map<String,FileEntry> files,FileEntry entry) throws IOException {
        require(files.putIfAbsent(entry.path(),entry)==null);
    }
    private static boolean full(Map<String,FileEntry> files,List<String> limits) {
        if (files.size()<ENTRY_LIMIT) return false;
        if (!limits.contains("达到文件条目预算")) limits.add("达到文件条目预算");
        return true;
    }
    private static void require(boolean ok) throws IOException {
        if (!ok) throw new PlatformIssue("平台身份、访问状态或清单结构无法核对");
    }
    static String diagnosis(IOException failure) {
        return failure instanceof PlatformIssue ? failure.getMessage() : "响应格式或传输未通过校验";
    }
    private static final class PlatformIssue extends IOException {
        @Serial private static final long serialVersionUID=1L;
        PlatformIssue(String message) { super(message); }
    }
    @Override public void close() { client.close(); }
}
