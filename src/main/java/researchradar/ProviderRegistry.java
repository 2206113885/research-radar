/* 进程内的服务商选择和依赖注入。应用启动使用 ChatGPT，会话和模型仍由原有私有仓库恢复。 */
package researchradar;

import java.io.IOException;
import java.util.*;

/** 选择与确认操作同步；网络推理通过任务携带的厂商身份分派，不读取可变的当前选项。 */
final class ProviderRegistry implements LlmProvider {
    private final Map<ProviderId,Configured> providers;
    private ProviderId active=ProviderId.CHATGPT;
    private String generation=UUID.randomUUID().toString();

    ProviderRegistry(Configured... installed) {
        var entries=new EnumMap<ProviderId,Configured>(ProviderId.class);
        for(var p:installed) if(entries.put(p.id(),p)!=null) throw new IllegalArgumentException("重复的模型服务");
        if(entries.size()!=ProviderId.values().length) throw new IllegalArgumentException("模型服务装配不完整");
        providers=Map.copyOf(entries);
    }
    synchronized Configured current() { return providers.get(active); }
    synchronized void switchTo(ProviderId next) {
        if(next!=active) { active=next; invalidate(); }
    }
    /** 来回切换到同名模型也须重新确认，旧页面的指纹不能复活。 */
    synchronized void invalidate() { generation=UUID.randomUUID().toString(); }
    synchronized Status status() throws IOException {
        var status=current().status();
        if(status.selection().isEmpty() || !status.permitted()) return status.withChoice("");
        return status.withChoice(Choice.bind(status.choice(),generation));
    }
    @Override public synchronized Choice selected() throws IOException {
        return current().selected().withGeneration(generation);
    }
    @Override public synchronized List<Model> models(String revision) throws IOException { return current().models(revision); }
    @Override public Output infer(Choice choice,String instructions,String input) throws IOException {
        return providers.get(choice.provider()).infer(choice,instructions,input);
    }
}
