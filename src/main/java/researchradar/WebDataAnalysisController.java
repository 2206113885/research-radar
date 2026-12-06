/* 数据分析 REST 入口。复用现有回环写保护，所有 POST 参数是路径中的内部标识或受限选择。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 后台仅接受一个清单、获取或分析任务，状态轮询不触发 I/O 操作。 */
@RestController
@RequestMapping("/api/v1/data-analysis")
final class WebDataAnalysisController implements AutoCloseable {
    private final DataAnalysisStore store;
    private final DataPlatforms platforms;
    private final DataFiles files;
    private final Clock clock;
    private final boolean enabled;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Map<UUID,Job> recent=new LinkedHashMap<>();
    private UUID active;

    WebDataAnalysisController(DataAnalysisStore store,DataPlatforms platforms,DataFiles files,Clock clock,
                              @Value("${radar.web.scan-enabled:false}") boolean enabled) {
        this.store=store; this.platforms=platforms; this.files=files; this.clock=clock; this.enabled=enabled;
    }

    /** 完成状态携带可重查的事件类型与服务端实测耗时，避免在轮询响应中反复发送数据。 */
    record Job(String action,boolean active,String failure,Long elapsedMillis) {}
    record Overview(boolean enabled,boolean busy,String importDirectory,DataAnalysisStore.View history) {}

    @GetMapping("/{kind}/{key}")
    Overview list(@PathVariable("kind") String kind,@PathVariable("key") String key,
                  @RequestParam(name="page",defaultValue="0") String page,
                  @RequestParam(name="observation",defaultValue="") String observation,
                  @RequestParam(name="snapshot",defaultValue="") String snapshot,
                  @RequestParam(name="report",required=false) UUID report) throws SQLException,IOException {
        return new Overview(enabled,busy(),DataFiles.IMPORT_DIRECTORY,
                store.view(owner(kind,key),WebService.number(page),observation.isEmpty()?null:observationSequence(observation),
                        snapshot.isEmpty()?null:DataAnalysisStore.Snapshot.parse(snapshot),report));
    }

    @GetMapping("/imports")
    List<DataFiles.ImportChoice> imports() throws IOException { return files.choices(); }

    @GetMapping("/jobs/{id}")
    synchronized Job job(@PathVariable("id") UUID id) {
        var job=recent.get(id);
        if (job==null) throw new NoSuchElementException();
        return job;
    }

    @GetMapping("/{kind}/{key}/inspections/{id}")
    Object inspection(@PathVariable("kind") String kind,@PathVariable("key") String key,@PathVariable("id") UUID id)
            throws SQLException,IOException {
        return wire(store.inspection(owner(kind,key).key(),id));
    }

    @GetMapping("/{kind}/{key}/files/{id}")
    DataAnalysisStore.FileRef file(@PathVariable("kind") String kind,@PathVariable("key") String key,@PathVariable("id") UUID id)
            throws SQLException,IOException {
        return store.file(owner(kind,key).key(),id);
    }

    @GetMapping("/{kind}/{key}/reports/{id}")
    ResponseEntity<byte[]> report(@PathVariable("kind") String kind,@PathVariable("key") String key,@PathVariable("id") UUID id,
                                  @RequestParam(name="format",defaultValue="json") String format) throws SQLException,IOException {
        var result=store.report(owner(kind,key).key(),id);
        String json=HistoryDatabase.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(result);
        if (format.equals("json")) return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
                .body(json.getBytes(StandardCharsets.UTF_8));
        if (!format.equals("markdown")) throw new WebCandidateQuery.InvalidParameter("报告格式无效");
        // JSON 字符串会转义文件内容中的换行。动态字段全部留在固定代码块内。
        String markdown="# 数据集探索性分析报告\n\n```json\n"+json+"\n```\n";
        return ResponseEntity.ok().contentType(new MediaType("text","markdown",StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\"data-analysis-"+id+".md\"")
                .body(markdown.getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping({"/{kind}/{key}/manifest/{index}","/{kind}/{key}/manifest/{index}/observation/{observation}"})
    synchronized ResponseEntity<?> manifest(@PathVariable("kind") String kind,@PathVariable("key") String key,
            @PathVariable("index") int index,@PathVariable(name="observation",required=false) String observation)
            throws SQLException,IOException {
        if (active!=null) return conflict();
        var owner=owner(kind,key);
        return inventory(owner,at(observation==null?store.targets(owner):store.fixedTargets(owner,observationSequence(observation)),index));
    }

    /** 固定快照只使用库内记录号、具体 DOI 和版本标签，沿用同一空 POST 写入边界。 */
    @PostMapping("/{kind}/{key}/manifest/{index}/snapshot/{source}/{number}")
    synchronized ResponseEntity<?> snapshotManifest(@PathVariable("kind") String kind,@PathVariable("key") String key,
            @PathVariable("index") int index,@PathVariable("source") String source,@PathVariable("number") String number)
            throws SQLException,IOException {
        if (active!=null) return conflict();
        var owner=owner(kind,key);
        return inventory(owner,at(store.fixedTargets(owner,DataAnalysisStore.Snapshot.parse(source+":"+number)),index));
    }

    private ResponseEntity<?> inventory(RelationSources.Node owner,DataPlatforms.Target target) {
        return submit("manifest",id -> store.inspection(owner.key(),id,"manifest",clock.instant(),platforms.inventory(target)));
    }

    /** 观察号来自持久化数字主键，不能用来传入平台地址、路径或任意提交。 */
    private static long observationSequence(String raw) {
        try {
            long sequence=Long.parseLong(raw);
            if (sequence>0 && Long.toString(sequence).equals(raw)) return sequence;
        } catch (NumberFormatException invalid) { /* 统一按无效的业务参数报告。 */ }
        throw new WebCandidateQuery.InvalidParameter("仓库观察编号无效");
    }

    @PostMapping("/{kind}/{key}/viewer")
    synchronized ResponseEntity<?> viewer(@PathVariable("kind") String kind,@PathVariable("key") String key)
            throws SQLException,IOException {
        if (active!=null) return conflict();
        var owner=owner(kind,key);
        var target=at(store.targets(owner),0);
        if (!target.platform().equals(DataPlatforms.HUB)) throw new NoSuchElementException();
        return submit("viewer",id -> store.inspection(owner.key(),id,"viewer",clock.instant(),platforms.inspectViewer(target,"","")));
    }

    /** Config 与 Split 从已取得的同资源 splits 原文选取，不从用户接受远端地址。 */
    @PostMapping("/{kind}/{key}/viewer/{inspection}/{index}")
    synchronized ResponseEntity<?> viewerSplit(@PathVariable("kind") String kind,@PathVariable("key") String key,
            @PathVariable("inspection") UUID inspection,@PathVariable("index") int index) throws SQLException,IOException {
        if (active!=null) return conflict();
        var owner=owner(kind,key);
        var target=at(store.targets(owner),0);
        var previous=HistoryDatabase.JSON.treeToValue(store.inspection(owner.key(),inspection),DataPlatforms.Viewer.class);
        if (!target.path().equals(previous.repository())) throw new NoSuchElementException();
        for (var response:previous.evidence()) {
            if (!java.net.URI.create(response.uri()).getPath().equals("/splits") || response.httpStatus()!=200) continue;
            var pairs=HistoryDatabase.JSON.readTree(response.body()).path("splits");
            var selected=pairs.get(index);
            if (selected==null || !target.path().equals(selected.path("dataset").asText(target.path())))
                throw new NoSuchElementException();
            return submit("viewer",id -> store.inspection(owner.key(),id,"viewer",clock.instant(),
                    platforms.inspectViewer(target,selected.path("config").asText(),selected.path("split").asText())));
        }
        throw new NoSuchElementException();
    }

    /** 官方下载只接收持久化清单内的普通文件位置。 */
    @PostMapping("/{kind}/{key}/download/{inspection}/{index}")
    synchronized ResponseEntity<?> download(@PathVariable("kind") String kind,@PathVariable("key") String key,
            @PathVariable("inspection") UUID inspection,@PathVariable("index") int index) throws SQLException,IOException {
        if (active!=null) return conflict();
        String owner=owner(kind,key).key();
        var manifest=manifest(owner,inspection);
        var entry=at(manifest.files(),index);
        if (!entry.downloadable()) throw new WebCandidateQuery.InvalidParameter("此条目使用手工导入");
        return acquire(owner,inspection,manifest,entry,null);
    }

    /** 手工导入可只关联资源，也可明确声明与清单条目的对应关系。 */
    @PostMapping({"/{kind}/{key}/import/{encoded}","/{kind}/{key}/import/{encoded}/{inspection}/{index}"})
    synchronized ResponseEntity<?> importFile(@PathVariable("kind") String kind,@PathVariable("key") String key,
            @PathVariable("encoded") String encoded,@PathVariable(name="inspection",required=false) UUID inspection,
            @PathVariable(name="index",required=false) Integer index) throws SQLException,IOException {
        if (active!=null) return conflict();
        var owner=owner(kind,key);
        store.targets(owner);
        String name=filename(encoded);
        var manifest=inspection==null?null:manifest(owner.key(),inspection);
        var entry=manifest==null?null:at(manifest.files(),index);
        if (entry!=null && Set.of("directory","symlink","submodule","unknown").contains(entry.type()))
            throw new WebCandidateQuery.InvalidParameter("只能绑定普通数据文件条目");
        return acquire(owner.key(),inspection,manifest,entry,name);
    }

    @PostMapping("/{kind}/{key}/analyze/{file}")
    synchronized ResponseEntity<?> analyze(@PathVariable("kind") String kind,@PathVariable("key") String key,
                                           @PathVariable("file") UUID file) throws SQLException,IOException {
        if (active!=null) return conflict();
        String owner=owner(kind,key).key();
        var input=store.file(owner,file);
        return submit("profile", id -> {
            Instant start=clock.instant();
            JsonNode analyzed;
            try { analyzed=files.profile(input.data()); }
            catch (IOException failure) {
                if (Thread.currentThread().isInterrupted()) throw failure;
                analyzed=DuckDataProfile.failed("无法读取或核对私有缓存及分析副本");
            }
            Instant end=clock.instant();
            if (end.isBefore(start)) end=start;
            var report=HistoryDatabase.JSON.createObjectNode().put("id",id.toString()).put("resource",owner)
                    .put("startedAt",start.toString()).put("finishedAt",end.toString());
            report.set("file",HistoryDatabase.JSON.valueToTree(input));
            report.set("analysis",analyzed);
            store.report(owner,id,file,start,end,report);
        });
    }

    private DataPlatforms.Manifest manifest(String owner,UUID id) throws SQLException,IOException {
        var node=store.inspection(owner,id);
        if (!node.has("files")) throw new NoSuchElementException();
        return HistoryDatabase.JSON.treeToValue(node,DataPlatforms.Manifest.class);
    }

    private ResponseEntity<?> acquire(String owner,UUID proof,DataPlatforms.Manifest manifest,
                                       DataPlatforms.FileEntry entry,String local) {
        return submit("file",id -> {
            var stored=files.acquire(platforms,manifest,entry,local);
            store.file(owner,id,proof,clock.instant(),stored);
        });
    }

    private interface Work { void run(UUID id) throws IOException,SQLException; }
    private synchronized boolean busy() { return active!=null; }
    private ResponseEntity<Map<String,UUID>> submit(String action,Work work) {
        UUID id=UUID.randomUUID();
        long accepted=System.nanoTime();
        active=id;
        recent.put(id,new Job(action,true,"",null));
        if (recent.size()>100) recent.remove(recent.keySet().iterator().next());
        worker.submit(() -> {
            String failure="";
            try { work.run(id); }
            catch (DataFiles.FileIssue issue) { failure=issue.getMessage(); }
            catch (IOException issue) { failure=DataPlatforms.diagnosis(issue); }
            catch (SQLException | RuntimeException issue) { failure="任务或持久化结果未确认，请按编号核对历史"; }
            finally {
                long elapsed=TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-accepted);
                synchronized (this) { recent.put(id,new Job(action,false,failure,elapsed)); active=null; }
            }
        });
        return ResponseEntity.accepted().body(Map.of("id",id));
    }

    private static ResponseEntity<WebDto.Error> conflict() {
        return ResponseEntity.status(409).body(new WebDto.Error("EDA_ACTIVE","已有数据分析任务"));
    }
    private static RelationSources.Node owner(String kind,String key) {
        if (kind.equals("paper")) throw new NoSuchElementException();
        return RelationSources.Node.requested(kind,key,0);
    }
    private static <T> T at(List<T> values,int i) {
        if (i<0 || i>=values.size()) throw new NoSuchElementException();
        return values.get(i);
    }

    /** 只对一个平级文件名做十六进制传输，保留中文和空格。 */
    private static String filename(String encoded) {
        try {
            if (encoded.length()>1920) throw new IllegalArgumentException();
            String name=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(HexFormat.of().parseHex(encoded))).toString();
            if (DataFiles.safeName(name) && DataFiles.format(name)!=null) return name;
        } catch (IOException | IllegalArgumentException invalid) { /* 使用下方一致诊断。 */ }
        throw new WebCandidateQuery.InvalidParameter("导入文件名无效");
    }

    /** MVC 使用 Jackson 3，此处把历史模块的 Jackson 2 树重解码成普通 Java 对象。 */
    private static Object wire(JsonNode node) {
        return HistoryDatabase.JSON.convertValue(node,Object.class);
    }

    @Override public void close() { worker.shutdownNow(); }
}
