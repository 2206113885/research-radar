/* 关联工作台 API。继续使用全局回环地址、Origin、控制头和空 POST 正文边界。 */
package researchradar;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 一个后台任务位置供提取、核验与文献查询共用，数据库保存已完成操作。 */
@RestController
@RequestMapping("/api/v1/relations")
final class WebRelationController implements AutoCloseable {
    private final RelationStore store;
    private final RelationLookup lookup;
    private final boolean enabled;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    /** 活跃编号与不确定提交受控制器锁保护。 */
    private UUID active;
    private final Map<UUID,String> uncertain=new LinkedHashMap<>();

    /** @param store 已配置的关系存储 @param lookup 固定官方查询适配器 @param enabled 本机写开关 */
    WebRelationController(RelationStore store,RelationLookup lookup,
                          @Value("${radar.web.scan-enabled:false}") boolean enabled) {
        this.store=store; this.lookup=lookup; this.enabled=enabled;
    }

    /** 同一节点分页显示正向和逆向证据，旧模型只返回升级状态。 */
    @GetMapping("/nodes/{kind}/{key}/{version}")
    RelationStore.View list(@PathVariable("kind") String kind,@PathVariable("key") String key,
                            @PathVariable("version") int version,@RequestParam(name="page",defaultValue="0") String page)
            throws SQLException,IOException {
        return store.list(RelationSources.Node.requested(kind,key,version),WebService.number(page),busy(),enabled);
    }

    /** 提取只用本地输入。补充元数据须由另一次点击明确授权。 */
    @PostMapping("/nodes/{kind}/{key}/{version}/{action}")
    synchronized ResponseEntity<?> sourceJob(@PathVariable("kind") String kind,@PathVariable("key") String key,
            @PathVariable("version") int version,@PathVariable("action") String action) throws SQLException,IOException {
        var node=RelationSources.Node.requested(kind,key,version);
        if (!List.of("extract","enrich").contains(action)) throw new NoSuchElementException();
        if (active!=null) return busyResponse();
        var source=store.source(node);
        if (action.equals("enrich") && source.official()==null)
            throw new WebCandidateQuery.InvalidParameter("没有唯一的官方标识可供查询");
        return submit(id -> {
            if (action.equals("extract")) store.extract(id,node);
            else store.enrich(id,node,source,lookup);
        },action,node.key(),null);
    }

    /** 验证仅接受已存证据编号，从证据读取标识以构造确切查询。 */
    @PostMapping("/edges/{edge}/verify")
    synchronized ResponseEntity<?> verify(@PathVariable("edge") long edge) throws SQLException,IOException {
        if (active!=null) return busyResponse();
        store.checkEdge(edge);
        return submit(id -> store.verify(id,edge,lookup),"verify","",edge);
    }

    /** hex 路径对 UTF-8 查询逐字节编码，可容纳 DOI 斜线并继续使用既有空 POST 边界。 */
    @PostMapping("/literature/{mode}/{encoded}")
    synchronized ResponseEntity<?> literature(@PathVariable("mode") String mode,@PathVariable("encoded") String encoded)
            throws SQLException {
        if (!List.of("title","keywords","doi").contains(mode) || encoded.length()>1600)
            throw new WebCandidateQuery.InvalidParameter("查询模式或长度无效");
        String term;
        try { term=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(HexFormat.of().parseHex(encoded))).toString().strip(); }
        catch (IOException | IllegalArgumentException invalid) {
            throw new WebCandidateQuery.InvalidParameter("文献查询编码无效");
        }
        if (term.isBlank() || !RelationEvidence.validText(term) || term.codePointCount(0,term.length())>200
                || term.codePoints().anyMatch(Character::isISOControl)
                || mode.equals("doi") && RelationIdentity.parse(term,RelationIdentity.Kind.DOI)==null)
            throw new WebCandidateQuery.InvalidParameter("请检查题名、关键词或 DOI");
        if (active!=null) return busyResponse();
        store.ready();
        return submit(id -> store.literature(id,mode,term,lookup),"literature",mode,null);
    }

    /** 任务轮询只读状态或数据库事件。 */
    @GetMapping("/jobs/{id}")
    Job job(@PathVariable("id") UUID id) throws SQLException,IOException {
        synchronized (this) {
            if (id.equals(active)) return new Job(true,null,"");
        }
        var event=store.event(id);
        if (event!=null) return new Job(false,event,"");
        synchronized (this) {
            if (uncertain.containsKey(id)) return new Job(false,null,uncertain.get(id));
        }
        throw new NoSuchElementException();
    }

    /** 文献查询历史可从页面重新进入。 */
    @GetMapping("/literature")
    Literature literature() throws SQLException,IOException { return new Literature(store.literature(),busy(),enabled); }

    record Job(boolean active,RelationStore.Event event,String failure) {}
    record Literature(List<RelationStore.Event> events,boolean active,boolean enabled) {}

    /** 接纳和清理占位均由一个监视器保护，工作在线程上执行。 */
    private interface Work { void run(UUID id) throws SQLException,IOException; }
    private synchronized boolean busy() { return active!=null; }
    private static ResponseEntity<WebDto.Error> busyResponse() {
        return ResponseEntity.status(409).body(new WebDto.Error("RELATION_ACTIVE","已有科研关联任务"));
    }
    private ResponseEntity<Map<String,UUID>> submit(Work work,String action,String source,Long edge) {
        var id=UUID.randomUUID();
        active=id;
        worker.submit(() -> {
            try { work.run(id); }
            catch (IllegalStateException failure) {
                try { store.failure(id,action,source,edge,"关联任务超过本次证据预算"); }
                catch (SQLException | IOException unconfirmed) { remember(id); }
            } catch (SQLException | IOException | RuntimeException failure) { remember(id); }
            finally { synchronized (this) { active=null; } }
        });
        return ResponseEntity.accepted().body(Map.of("id",id));
    }

    /** 不自动重发结果不确定的写入，使用原任务 ID 查询事务结果。 */
    private synchronized void remember(UUID id) {
        uncertain.put(id,"任务执行或数据库提交未确认，编号 " + id);
        if (uncertain.size()>100) uncertain.remove(uncertain.keySet().iterator().next());
    }

    /** 关闭容器时中断等待和在途平台请求。 */
    @Override public void close() { worker.shutdownNow(); }
}
