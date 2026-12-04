/* 已确认的模型任务由独立工作线程执行。每个任务最多发送一个推理请求，没有隐式队列或重试。 */
package researchradar;

import java.io.IOException;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;

/** 接纳与状态替换在同一实例上串行；接受响应只意味着取得一个任务槽。 */
final class AnalysisJobs implements AutoCloseable {
    /** 终态仅公开实际观测，不把选定模型填入响应模型，也不估算缺失的 Token 数。 */
    record Task(UUID id,String provider,String requestedModel,String baseId,int version,String state,boolean active,int requests,long elapsedMillis,
                String terminalEvent,String actualModel,Map<String,Long> usage) {}
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final LlmProvider provider;
    private final FullTextStore full;
    private final AnalysisHistory history;
    /** 与科研机会任务共享。许可覆盖准备、单次请求和结果登记。 */
    private final Semaphore inference;
    private volatile Task task;
    AnalysisJobs(LlmProvider provider,FullTextStore full,AnalysisHistory history) {
        this(provider,full,history,new Semaphore(1));
    }
    AnalysisJobs(LlmProvider provider,FullTextStore full,AnalysisHistory history,Semaphore inference) {
        this.provider=provider; this.full=full; this.history=history; this.inference=inference;
    }
    Task task() { return task; }
    synchronized Task start(String base,int version,String mode,int first,int last,boolean test,String confirmedChoice) throws IOException,SQLException {
        if(task!=null && task.active()) throw new PlanHttp.Failure("已有活跃推理任务");
        var choice=provider.selected();
        if(!choice.fingerprint().equals(confirmedChoice)) throw new PlanHttp.Failure("服务商、账户或模型已改变，请重新确认");
        if (!inference.tryAcquire()) throw new PlanHttp.Failure("已有活跃推理任务");
        try {
            UUID id=UUID.randomUUID();
            if(!test) history.begin(id,base,version,mode,choice);
            var accepted=new Task(id,choice.provider().label,choice.model(),base,version,"已接纳",true,0,0,null,null,Map.of());
            task=accepted;
            worker.submit(()->{
                try { run(accepted,choice,mode,first,last,test); }
                finally { inference.release(); }
            });
            return accepted;
        } catch(SQLException | RuntimeException failure) {
            inference.release();
            throw failure;
        }
    }
    private void stage(Task t,String state) {
        task=new Task(t.id(),t.provider(),t.requestedModel(),t.baseId(),t.version(),state,true,0,0,null,null,Map.of());
    }
    /** 准备、推理、验证三个阶段分别可见。崩溃时数据库保留“结果待确认”，不自动重发请求。 */
    private void run(Task t,LlmProvider.Choice choice,String mode,int first,int last,boolean test) {
        long started=System.nanoTime(); int requests=0; String terminal=null;
        String result; LlmProvider.Output output=null; List<PaperAnalysis.Claim> claims=null;
        try {
            stage(t,"正在准备输入");
            PaperAnalysis.Source source=null;
            if(!test) {
                source=full.analysisInput(t.baseId(),t.version(),mode,first,last);
                history.bind(t.id(),source);
            }
            stage(t,"正在推理");
            output=provider.infer(choice,test?"Return exactly OK.":PaperAnalysis.instructions(source),test?"Connection test":source.input());
            requests=1; terminal=output.terminal();
            stage(t,"正在校验");
            if(test && !output.text().strip().equals("OK")) throw new PlanHttp.Failure("输出格式错误");
            if(!test) claims=PaperAnalysis.validate(source,output.text());
            result=test?"连接测试成功":"分析成功";
        } catch(PlanHttp.Failure known) {
            result=known.getMessage();
            if(known.inferenceAttempted) {
                requests=1;
                terminal=known.terminalEvent;
                output=known.observation;
            }
        }
        catch(SQLException failure) { result="数据库操作待确认"; }
        catch(IOException | RuntimeException failure) { result="分析输入或服务响应异常"; }
        if(!test) try { history.finish(t.id(),result,output,claims); }
        catch(SQLException | IOException | RuntimeException failure) { result="分析结果保存待确认"; }
        task=new Task(t.id(),t.provider(),t.requestedModel(),t.baseId(),t.version(),result,false,requests,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-started),
                terminal,output==null?null:output.model(),output==null?Map.of():output.usage());
    }
    @Override public void close() { worker.shutdownNow(); }
}
