/* 科研业务只依赖目录、不可变选择与推理结果。厂商的认证与传输分别由适配器实现。 */
package researchradar;

import java.io.IOException;
import java.util.*;

/** 策略接口：任务准备和引文校验可以复用，每一种推理用量来源保留独立身份。 */
interface LlmProvider {
    /** 可选限制来自该目录实际返回的元数据；空值代表该目录没有报告。 */
    record Model(String slug,String name,Long contextWindow,Integer maxOutputTokens) {
        Model(String slug,String name) { this(slug,name,null,null); }
    }
    /** 修订代表凭据配置，generation 代表当前工作台选项；任务保存完整快照供后台线程使用。 */
    record Choice(ProviderId provider,String revision,Model target,String generation,String recipient,String protocol) {
        Choice(ProviderId provider,String revision,Model target,String generation) {
            this(provider,revision,target,generation,provider.recipient,provider.protocol());
        }
        Choice(ProviderId provider,String revision,String model) { this(provider,revision,new Model(model,model),""); }
        String model() { return target.slug(); }
        Choice withGeneration(String version) { return new Choice(provider,revision,target,version,recipient,protocol); }
        String fingerprint() {
            return bind(Fingerprints.hex(provider.name()+"\n"+revision+"\n"+model()+"\n"+recipient+"\n"+protocol),generation);
        }
        /** 绑定读取该账户快照时的页面选择代次，避免第二次读取凭据造成跨账户确认。 */
        static String bind(String original,String generation) {
            return generation.isEmpty()?original:Fingerprints.hex(original+"\n"+generation);
        }
    }
    /** 所有字段可公开。configured 说明本机配置，connected 说明登录或目录认证，推理成功另看任务。 */
    record Status(boolean connected,boolean permitted,boolean waiting,String notice,String selection,boolean registered,
                  String choice,String account,boolean configured) {
        Status withChoice(String token) { return new Status(connected,permitted,waiting,notice,selection,registered,token,account,configured); }
    }
    /** 保存协议实际终止标记。原有 Responses 适配器只在 completed 返回成功。 */
    record Output(String model,String text,Map<String,Long> usage,String terminal) {
        Output(String model,String text,Map<String,Long> usage) { this(model,text,usage,"response.completed"); }
    }
    List<Model> models(String revision) throws IOException;
    Choice selected() throws IOException;
    Output infer(Choice choice,String instructions,String input) throws IOException;

    /** 设置页只依赖此接口操作已注册适配器；OAuth 浏览器登录保留在单独的会话模块中。 */
    interface Configured extends LlmProvider {
        ProviderId id();
        /** 本地实现返回已经验证的回环地址，云端沿用接收方名称。 */
        default String recipient() { return id().recipient; }
        Status status() throws IOException;
        String revision() throws IOException;
        void choose(String revision,Model model) throws IOException;
    }
}
