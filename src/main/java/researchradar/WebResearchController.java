/* 科研机会 REST。模型请求只通过受本机过滤器保护的空 POST 接纳，导出只读取历史。 */
package researchradar;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 负责参数、状态和媒体类型，证据组装、推理及事务由业务对象承担。 */
@RestController
@RequestMapping("/api/v1/research")
final class WebResearchController {
    private final ResearchEvidenceStore evidence;
    private final ResearchOpportunityStore store;
    private final ResearchJobs jobs;
    WebResearchController(ResearchEvidenceStore evidence,ResearchOpportunityStore store,ResearchJobs jobs) {
        this.evidence=evidence; this.store=store; this.jobs=jobs;
    }

    @GetMapping("/sources/{kind}/{id}")
    ResearchEvidenceStore.Catalog catalog(@PathVariable("kind") String kind,@PathVariable("id") String id,
            @RequestParam(name="anchor",defaultValue="") String anchor,
            @RequestParam(name="version",defaultValue="") String version,
            @RequestParam(name="selection",defaultValue="") String selection)
            throws SQLException,IOException {
        return evidence.catalog(owner(kind,id),version,anchor,selection(selection));
    }

    @GetMapping("/sources/{kind}/{id}/preview")
    ResponseEntity<ResearchJobs.Preview> preview(@PathVariable("kind") String kind,@PathVariable("id") String id,
            @RequestParam("version") String version,@RequestParam(name="selection",defaultValue="") String selection)
            throws SQLException,IOException {
        var snapshot=evidence.prepare(owner(kind,id),version,selection(selection));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(jobs.preview(snapshot));
    }

    /** 目录的精确补查和预览提交共享请求大小及分隔语法。 */
    private static List<String> selection(String raw) {
        if (raw.length()>1000) throw ResearchEvidence.invalid("证据选择超出请求预算");
        return raw.isEmpty()?List.of():List.of(raw.split(",",-1));
    }

    @PostMapping("/confirm/{id}")
    ResponseEntity<ResearchJobs.Task> confirm(@PathVariable("id") UUID id) throws IOException,SQLException {
        return ResponseEntity.accepted().body(jobs.start(id));
    }

    @GetMapping("/jobs/{id}")
    ResearchJobs.Task task(@PathVariable("id") UUID id) { return jobs.task(id); }

    @GetMapping("/history")
    ResearchOpportunityStore.Page history(@RequestParam(name="owner",defaultValue="") String owner,
            @RequestParam(name="direction",defaultValue="") String direction,@RequestParam(name="type",defaultValue="") String type,
            @RequestParam(name="feasibility",defaultValue="") String feasibility,@RequestParam(name="page",defaultValue="0") String page)
            throws SQLException {
        if (!owner.isEmpty() && !owner.matches("(candidate|resource):(0|[1-9][0-9]{0,18})")
                || !direction.isEmpty() && !ResearchEvaluation.DIRECTIONS.contains(direction)
                || !type.isEmpty() && !ResearchEvaluation.TYPES.contains(type)
                || !feasibility.isEmpty() && !ResearchEvaluation.FEASIBILITY.contains(feasibility))
            throw ResearchEvidence.invalid("科研机会筛选值不受支持");
        return store.list(owner,direction,type,feasibility,WebService.number(page));
    }

    @GetMapping("/history/{id}")
    ResponseEntity<?> report(@PathVariable("id") UUID id,@RequestParam(name="format",defaultValue="json") String format)
            throws SQLException,IOException {
        var report=store.report(id);
        var value=HistoryDatabase.JSON.createObjectNode();
        value.set("entry",HistoryDatabase.JSON.valueToTree(report.entry()));
        value.put("sha256",report.sha256()).put("terminal",report.terminal()).put("evidence",report.evidence());
        value.set("usage",report.usage()); value.set("evaluation",report.evaluation());
        // JSON 作为结构，Markdown 中的科研文本一律放进缩进文字块。
        if (format.equals("json")) return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON).body(HistoryDatabase.JSON.writeValueAsBytes(value));
        if (!format.equals("markdown")) throw ResearchEvidence.invalid("导出格式需要 json 或 markdown");
        var markdown=ResearchMarkdown.render(report);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(new MediaType("text","plain",StandardCharsets.UTF_8)).body(markdown);
    }

    private static RelationSources.Node owner(String kind,String id) {
        if (!Set.of("candidate","resource").contains(kind)) throw new NoSuchElementException();
        return RelationSources.Node.requested(kind,id,0);
    }
}
