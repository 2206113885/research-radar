/* 会员推理任务由独立工作线程执行。确认一次最多发一个 Responses 请求，没有隐式队列或重试。 */
package researchradar;

import java.io.IOException;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;

/** 接纳与状态替换在同一实例上串行；接受响应只意味着取得一个任务槽。 */
final class AnalysisJobs implements AutoCloseable {
    record Task(UUID id,String baseId,int version,String state,boolean active) {}
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final LlmProvider provider;
    private final FullTextStore full;
    private final AnalysisHistory history;
    private volatile Task task;
    AnalysisJobs(LlmProvider provider,FullTextStore full,AnalysisHistory history) {
        this.provider=provider; this.full=full; this.history=history;
    }
    Task task() { return task; }
    synchronized Task start(String base,int version,String mode,int first,int last,boolean test,String confirmedChoice) throws IOException,SQLException {
        if(task!=null && task.active()) throw new PlanHttp.Failure("已有活跃推理任务");
        var choice=provider.selected();
        if(!choice.fingerprint().equals(confirmedChoice)) throw new PlanHttp.Failure("账户或模型已改变，请重新确认");
        UUID id=UUID.randomUUID();
        if(!test) history.begin(id,base,version,mode,choice.model());
        var accepted=new Task(id,base,version,"已接纳",true);
        task=accepted;
        worker.submit(()->run(accepted,choice,mode,first,last,test));
        return accepted;
    }
    private void stage(Task t,String state,boolean active) { task=new Task(t.id(),t.baseId(),t.version(),state,active); }
    /** 准备、推理、验证三个阶段分别可见。崩溃时数据库保留“结果待确认”，不自动重发请求。 */
    private void run(Task t,LlmProvider.Choice choice,String mode,int first,int last,boolean test) {
        String result; LlmProvider.Output output=null; List<PaperAnalysis.Claim> claims=null;
        try {
            stage(t,"正在准备输入",true);
            PaperAnalysis.Source source=null;
            if(!test) {
                source=full.analysisInput(t.baseId(),t.version(),mode,first,last);
                history.bind(t.id(),source);
            }
            stage(t,"正在推理",true);
            output=provider.infer(choice,test?"Return exactly OK.":PaperAnalysis.instructions(source),test?"Connection test":source.input());
            stage(t,"正在校验",true);
            if(test && !output.text().strip().equals("OK")) throw new PlanHttp.Failure("输出格式错误");
            if(!test) claims=PaperAnalysis.validate(source,output.text());
            result=test?"连接测试成功":"分析成功";
        } catch(PlanHttp.Failure known) { result=known.getMessage(); }
        catch(SQLException failure) { result="数据库操作待确认"; }
        catch(IOException | RuntimeException failure) { result="分析输入或服务响应异常"; }
        if(!test) try { history.finish(t.id(),result,output,claims); }
        catch(SQLException | IOException | RuntimeException failure) { result="分析结果保存待确认"; }
        stage(t,result,false);
    }
    @Override public void close() { worker.shutdownNow(); }
}
