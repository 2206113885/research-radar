/* 科研机会确认及单次推理。确认绑定已看到的精确证据与实际接收方，调用与事务隔离。 */
package researchradar;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** 有界一次性预览券和单任务线程，与论文分析共享进程推理许可。 */
final class ResearchJobs implements AutoCloseable {
    private static final int TICKETS=32;
    private static final long EXPIRY_SECONDS=600;
    private final LinkedHashMap<UUID,Ticket> pending=new LinkedHashMap<>();
    private final LinkedHashMap<UUID,Task> recent=new LinkedHashMap<>();
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Semaphore inference;
    private final LlmProvider provider;
    private final ResearchOpportunityStore store;
    private final Clock clock;

    ResearchJobs(LlmProvider provider,ResearchOpportunityStore store,Semaphore inference,Clock clock) {
        this.provider=provider; this.store=store; this.inference=inference; this.clock=clock;
    }
    private record Ticket(ResearchEvidence.Snapshot source,LlmProvider.Choice choice,Instant expires) {}
    record Preview(UUID id,String evidence,String sha256,String provider,String recipient,String model,String protocol,
                   String template,String instructions,String expiresAt) {}
    record Task(UUID id,boolean active,String stage) {}

    /** 只读当前模型选择。未预览的证据、过期券或修改模型后遗留的券均不可启动。 */
    synchronized Preview preview(ResearchEvidence.Snapshot snapshot) throws IOException {
        var choice=provider.selected();
        var now=clock.instant();
        var instructions=ResearchEvaluation.instructions(snapshot);
        if (choice.provider().local() && instructions.getBytes(StandardCharsets.UTF_8).length
                +snapshot.input().getBytes(StandardCharsets.UTF_8).length>LocalProvider.inputCap(choice.target()))
            throw new PlanHttp.Failure("证据与指令超过所选本地模型的输入预算，请缩小范围");
        pending.values().removeIf(ticket->!ticket.expires().isAfter(now));
        if (pending.size()>=TICKETS) pending.pollFirstEntry();
        var id=UUID.randomUUID();
        var expires=now.plusSeconds(EXPIRY_SECONDS);
        pending.put(id,new Ticket(snapshot,choice,expires));
        return new Preview(id,snapshot.input(),snapshot.hash(),choice.provider().label,choice.recipient(),choice.model(),
                choice.protocol(),ResearchEvaluation.TEMPLATE,instructions,expires.toString());
    }

    /** 预览券也是任务 ID。启动确认后消费该券，重复提交与服务商切换均无法重发。 */
    synchronized Task start(UUID id) throws IOException,SQLException {
        var ticket=pending.get(id);
        if (ticket==null || !ticket.expires().isAfter(clock.instant())) throw new PlanHttp.Failure("证据预览已过期或已提交，请重新预览");
        if (!ticket.choice().fingerprint().equals(provider.selected().fingerprint()))
            throw new PlanHttp.Failure("服务商、账户或模型已改变，请重新预览");
        if (!inference.tryAcquire()) throw new PlanHttp.Failure("已有活跃推理任务");
        // 在写库前消费，失去提交确认时也不能让同一个 ID 再次发送。
        pending.remove(id);
        try {
            store.begin(id,ticket.source(),ticket.choice());
            var task=new Task(id,true,"accepted");
            recent.put(id,task);
            if (recent.size()>100) recent.pollFirstEntry();
            worker.submit(()->run(id,ticket));
            return task;
        } catch (SQLException | RuntimeException error) {
            inference.release();
            throw error;
        }
    }

    /** 任务状态不触发推理；进程重启可直接按同一 ID 查历史。 */
    synchronized Task task(UUID id) {
        var task=recent.get(id);
        if (task==null) throw new NoSuchElementException();
        return task;
    }

    private synchronized void stage(UUID id,boolean active,String state) { recent.put(id,new Task(id,active,state)); }

    /** 一次请求、一次结构校验、一次终态写入。非法模型文字仅记录脱敏诊断。 */
    private void run(UUID id,Ticket ticket) {
        long start=System.nanoTime();
        int requests=0;
        LlmProvider.Output output=null;
        String status="failed",diagnostic=null,terminal=null,result=null;
        try {
            stage(id,true,"inference");
            var source=ticket.source();
            output=provider.infer(ticket.choice(),ResearchEvaluation.instructions(source),source.input());
            requests=1;
            terminal=output.terminal();
            stage(id,true,"validation");
            status="invalid";
            result=ResearchEvaluation.validate(source,output.text());
            status="validated";
        } catch (PlanHttp.Failure failure) {
            diagnostic=failure.getMessage();
            if (failure.inferenceAttempted) {
                requests=1; output=failure.observation; terminal=failure.terminalEvent;
            }
        } catch (IOException | RuntimeException failure) {
            diagnostic=status.equals("invalid")?"输出无法通过结构校验":"模型请求或响应处理失败";
        } finally {
            try {
                store.finish(id,status,requests,TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start),diagnostic,terminal,output,result);
            } catch (SQLException | IOException | RuntimeException failure) { status="unconfirmed"; }
            synchronized (this) {
                inference.release();
                stage(id,false,status);
            }
        }
    }

    @Override public void close() { worker.shutdownNow(); }
}
