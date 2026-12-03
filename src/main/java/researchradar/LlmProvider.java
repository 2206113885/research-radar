/* 分析业务依赖此接口。具体服务负责在其授权目录中固定一次推理所用的账户与模型。 */
package researchradar;

import java.io.IOException;
import java.util.*;

/** 目录元素保留展示名与真实调用标识；选择对象绑定注册修订，防止后台任务切换账户。 */
interface LlmProvider {
    record Model(String slug,String name) {}
    record Choice(String registration,String model) {
        /** 给确认界面的公开摘要。切换工作区、重新授权或更换模型都会使旧确认失效。 */
        String fingerprint() {
            return Fingerprints.hex(registration+"\n"+model);
        }
    }
    record Output(String model,String text,Map<String,Long> usage) {}
    List<Model> models(String registration) throws IOException;
    Choice selected() throws IOException;
    Output infer(Choice choice,String instructions,String input) throws IOException;
}
