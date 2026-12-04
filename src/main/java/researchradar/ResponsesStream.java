/* Responses 公共事件解码器，只收集最终答案增量。厂商错误码按本次请求的身份解释。 */
package researchradar;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import researchradar.LlmProvider.Output;

/** 以事件而非到达的字节块为边界。中间推理、工具事件和其他非答案内容不会进入科研验证。 */
final class ResponsesStream {
    private ResponsesStream() {}
    /** 保留供应商返回的非负整数计数，包括 cached_tokens 等分项；缺失的计数保持未知。 */
    private static void collectUsage(com.fasterxml.jackson.databind.JsonNode node,String prefix,Map<String,Long> counts,int depth) {
        if(!node.isObject() || depth>3) return;
        for(var field:node.properties()) {
            if(!field.getKey().matches("[a-z_]{1,60}")) continue;
            String key=prefix+field.getKey();
            var value=field.getValue();
            if(value.isIntegralNumber() && value.canConvertToLong() && value.longValue()>=0) counts.put(key,value.longValue());
            else if(value.isObject()) collectUsage(value,key+".",counts,depth+1);
        }
    }
    /** 完成或失败都只记录服务端实报的模型和计数；失败时舍弃部分输出文本。 */
    private static Output observation(com.fasterxml.jackson.databind.JsonNode response,String text) {
        var usage=new LinkedHashMap<String,Long>();
        collectUsage(response.path("usage"),"",usage,0);
        String model=response.path("model").textValue();
        return new Output(model==null || model.isBlank()?null:model,text,Map.copyOf(usage));
    }

    /** 将终止事件附在受控异常上，使业务失败仍可与缺少终止事件的断流区分。 */
    private static PlanHttp.Failure terminalFailure(String reason,String type,Output output) {
        var failure=new PlanHttp.Failure(reason+"（"+type+"）");
        failure.terminalEvent=type;
        failure.observation=output;
        return failure;
    }

    /** SSE 的空行结束事件，多行 data 以换行连接；EOF、失败及不完整均不能代替 completed。 */
    static Output stream(InputStream input,ProviderId provider) throws IOException {
        var lines=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8));
        var data=new StringBuilder(); var text=new StringBuilder();
        String event="";
        for(String line; (line=lines.readLine())!=null;) {
            if(line.startsWith("data:")) {
                if(!data.isEmpty()) data.append('\n');
                data.append(line.substring(5).replaceFirst("^ ",""));
            } else if(line.startsWith("event:")) event=line.substring(6).strip();
            else if(line.isEmpty()) {
                if(data.isEmpty()) { event=""; continue; }
                var row=PlanHttp.JSON.readTree(data.toString());
                String type=PlanHttp.field(row,"type");
                if(!event.isEmpty() && !event.equals(type)) throw new PlanHttp.Failure("响应事件类型冲突");
                switch(type) {
                    case "response.output_text.delta" -> {
                        if(!row.path("delta").isTextual()) throw new PlanHttp.Failure("输出格式错误");
                        text.append(row.path("delta").textValue());
                    }
                    case "response.completed" -> {
                        var response=row.path("response");
                        var observed=observation(response,text.toString());
                        if(provider.local() && (response.hasNonNull("error") || response.hasNonNull("incomplete_details")))
                            throw terminalFailure("本地服务报告响应不完整",type,observed);
                        if(!"completed".equals(response.path("status").asText()) || observed.text().isBlank()
                                || observed.model()==null)
                            throw terminalFailure("推理未完成",type,observed);
                        return observed;
                    }
                    case "error","response.failed","response.incomplete" -> {
                        var error=type.equals("response.failed") ? row.path("response").path("error")
                                : row.has("error") ? row.path("error") : row;
                        boolean length=provider.local() && "max_output_tokens".equals(row.path("response")
                                .path("incomplete_details").path("reason").asText());
                        throw terminalFailure(PlanResponseError.reason(provider,error,length?"本地输出达到上限，请缩小范围":"推理未完成"),type,
                                observation(row.path("response"),""));
                    }
                    default -> { /* 生命周期、推理摘要等事件不会进入交付文本。 */ }
                }
                data.setLength(0); event="";
            }
        }
        throw new PlanHttp.Failure("响应流中断");
    }
}
