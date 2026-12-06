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
    /** 展示公开的服务信息、计费归属及应用预算。厂商目录提供的模型限制另外展示。 */
    record Service(ProviderId id,String label,String auth,String recipient,String billing,String variable,
                   int inputBytes,int responseBytes,Integer outputTokens,String protocol,Integer localTimeout,Integer textBytes,Long runtimeWindow) {
        Service(ProviderId id,String recipient,LlmProvider.Model model) {
            this(id,id.label,id.auth,recipient,id.billing,id.variable,PlanHttp.INPUT_BYTES,PlanHttp.RESPONSE_BYTES,
                    id==ProviderId.CHATGPT?null:Integer.valueOf(id.local()?LocalProvider.outputCap(model):ApiKeyProvider.OUTPUT_LIMIT),
                    id.protocol(),id.local()?LocalProvider.WAIT_SECONDS:null,id.local()?LocalProvider.inputCap(model):null,id.local()?model.contextWindow():null);
        }
    }
    record Settings(boolean enabled,Service service,List<Service> services,LlmProvider.Status session,List<LlmProvider.Model> models,String catalog,AnalysisJobs.Task task) {}
    private final PlanSession sessions;
    private final ProviderRegistry provider;
    private final AnalysisJobs jobs;
    private final AnalysisHistory history;
    private final boolean enabled;
    private List<LlmProvider.Model> models=List.of();
    private String revision="",catalog="";
    WebAnalysisController(PlanSession sessions,ProviderRegistry provider,AnalysisJobs jobs,AnalysisHistory history,
                          @Value("${radar.web.scan-enabled:false}") boolean enabled) {
        this.sessions=sessions; this.provider=provider; this.jobs=jobs; this.history=history; this.enabled=enabled;
    }
    /** GET 读取本地状态，不自动刷新令牌或访问模型服务。 */
    @GetMapping("/ai") synchronized Settings settings() throws IOException {
        var session=provider.status();
        if(!session.connected() || !revision.isEmpty() && !revision.equals(provider.current().revision())) clear();
        var active=provider.current();
        var unknown=new LlmProvider.Model("","");
        var chosen=active.id().local() && session.permitted()?active.selected().target():unknown;
        var service=new Service(active.id(),active.recipient(),chosen);
        return new Settings(enabled,service,Arrays.stream(ProviderId.values()).map(id->new Service(id,id.recipient,unknown)).toList(),
                session,models,catalog,jobs.task());
    }
    private void clear() { models=List.of(); revision=""; catalog=""; }
    /** 只接受已装配身份。切换仅改变本进程选择，OAuth 凭据不随之清除。 */
    @PostMapping("/ai/provider/{id}") synchronized Settings activate(@PathVariable("id") ProviderId id) throws IOException {
        if(provider.current().id()!=id) { provider.switchTo(id); clear(); }
        return settings();
    }
    private void require(ProviderId id) throws PlanHttp.Failure {
        if(provider.current().id()!=id) throw new PlanHttp.Failure("服务商已改变，请重新确认");
    }
    @PostMapping("/ai/login") synchronized Settings login() throws IOException { require(ProviderId.CHATGPT); sessions.login(); return settings(); }
    @PostMapping("/ai/logout") synchronized Settings logout() throws IOException { require(ProviderId.CHATGPT); sessions.logout(false); return settings(); }
    @PostMapping("/ai/disconnect") synchronized Settings disconnect() throws IOException { require(ProviderId.CHATGPT); sessions.logout(true); return settings(); }
    /** 保留旧会员目录入口。新入口还校验页面请求的目标厂商，防止过时页面向另一厂商发起验证。 */
    @PostMapping("/ai/catalog") synchronized Settings catalog() throws IOException { return catalog(ProviderId.CHATGPT); }
    @PostMapping("/ai/catalog/{id}") synchronized Settings catalog(@PathVariable("id") ProviderId id) throws IOException {
        require(id); clear(); provider.invalidate();
        String current=provider.current().revision();
        var available=provider.models(current);
        revision=current; models=available; catalog=UUID.randomUUID().toString();
        return settings();
    }
    @PostMapping("/ai/select/{key}/{index}") synchronized Settings select(@PathVariable("key") String key,
            @PathVariable("index") int index) throws IOException {
        if(!key.equals(catalog) || index<0 || index>=models.size()) throw new PlanHttp.Failure("目录已变更，请重新获取");
        provider.current().choose(revision,models.get(index)); provider.invalidate(); return settings();
    }
    @PostMapping("/ai/test/{choice}") synchronized ResponseEntity<AnalysisJobs.Task> test(@PathVariable("choice") String choice) throws IOException,SQLException {
        return ResponseEntity.accepted().body(jobs.start("",0,"test",0,0,true,choice));
    }
    @PostMapping("/paper-versions/{key}/{version}/analyses/{mode}/{first}/{last}/{choice}")
    synchronized ResponseEntity<AnalysisJobs.Task> start(@PathVariable("key") String key,@PathVariable("version") int version,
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

    /** 使用经过校验的基础身份和版本计算调查步骤状态。 */
    @GetMapping("/paper-versions/{key}/{version}/analysis-version")
    Map<String,String> versionState(@PathVariable("key") String key,@PathVariable("version") int version) throws SQLException {
        return Map.of("analysisVersion",history.versionState(WebFullTextController.identity(key,version),version));
    }
}
