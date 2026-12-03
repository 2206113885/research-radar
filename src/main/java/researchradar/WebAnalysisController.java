/* 工作台的模型设置与分析入口。POST 始终为空正文，注册、模型、范围均由固定路径表达。 */
package researchradar;

import java.io.IOException;
import java.sql.SQLException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 所有模型操作经过现有回环与显式写入保护。只返回状态、模型名及科研报告。 */
@RestController
@RequestMapping("/api/v1")
final class WebAnalysisController {
    record Settings(boolean enabled,PlanSession.Status session,List<LlmProvider.Model> models,String catalog,AnalysisJobs.Task task) {}
    private final PlanSession sessions;
    private final ChatGptProvider provider;
    private final AnalysisJobs jobs;
    private final AnalysisHistory history;
    private final boolean enabled;
    private List<LlmProvider.Model> models=List.of();
    private String revision="",catalog="";
    WebAnalysisController(PlanSession sessions,ChatGptProvider provider,AnalysisJobs jobs,AnalysisHistory history,
                          @Value("${radar.web.scan-enabled:false}") boolean enabled) {
        this.sessions=sessions; this.provider=provider; this.jobs=jobs; this.history=history; this.enabled=enabled;
    }
    /** GET 读取本地状态，不自动刷新令牌或访问模型服务。 */
    @GetMapping("/ai") synchronized Settings settings() throws IOException {
        var session=sessions.status();
        if(!session.connected() || !revision.isEmpty() && !revision.equals(sessions.revision())) clear();
        return new Settings(enabled,session,models,catalog,jobs.task());
    }
    private void clear() { models=List.of(); revision=""; catalog=""; }
    @PostMapping("/ai/login") Settings login() throws IOException { sessions.login(); return settings(); }
    @PostMapping("/ai/logout") Settings logout() throws IOException { sessions.logout(false); return settings(); }
    @PostMapping("/ai/disconnect") Settings disconnect() throws IOException { sessions.logout(true); return settings(); }
    /** 目录令牌只标记显示顺序，过期页面上的索引不能选中另一账户或刷新后的另一模型。 */
    @PostMapping("/ai/catalog") synchronized Settings catalog() throws IOException {
        clear();
        String current=sessions.revision();
        var available=provider.models(current);
        revision=current; models=available; catalog=UUID.randomUUID().toString();
        return settings();
    }
    @PostMapping("/ai/select/{key}/{index}") synchronized Settings select(@PathVariable("key") String key,
            @PathVariable("index") int index) throws IOException {
        if(!key.equals(catalog) || index<0 || index>=models.size()) throw new PlanHttp.Failure("目录已变更，请重新获取");
        sessions.select(revision,models.get(index).slug()); return settings();
    }
    @PostMapping("/ai/test/{choice}") ResponseEntity<AnalysisJobs.Task> test(@PathVariable("choice") String choice) throws IOException,SQLException {
        return ResponseEntity.accepted().body(jobs.start("",0,"test",0,0,true,choice));
    }
    @PostMapping("/paper-versions/{key}/{version}/analyses/{mode}/{first}/{last}/{choice}")
    ResponseEntity<AnalysisJobs.Task> start(@PathVariable("key") String key,@PathVariable("version") int version,
            @PathVariable("mode") String mode,@PathVariable("first") int first,@PathVariable("last") int last,
            @PathVariable("choice") String choice) throws IOException,SQLException {
        if(!Set.of("abstract","full").contains(mode) || first<0 || last<first || last>200 || first==0 && last!=0
                || mode.equals("abstract") && last!=0) throw new WebCandidateQuery.InvalidParameter("分析模式或页码无效");
        return ResponseEntity.accepted().body(jobs.start(WebFullTextController.identity(key,version),version,mode,first,last,false,choice));
    }
    @GetMapping("/paper-versions/{key}/{version}/analyses") List<AnalysisHistory.Entry> list(@PathVariable("key") String key,
            @PathVariable("version") int version,@RequestParam(name="offset",defaultValue="0") int offset) throws SQLException {
        if(offset<0) throw new WebCandidateQuery.InvalidParameter("分页位置无效");
        return history.list(WebFullTextController.identity(key,version),version,offset);
    }
    @GetMapping("/analyses/{id}") AnalysisHistory.Report report(@PathVariable("id") UUID id) throws SQLException,IOException {
        return history.report(id);
    }
}
