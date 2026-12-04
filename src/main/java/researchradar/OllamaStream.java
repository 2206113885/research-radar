/* Ollama 原生 Chat 的逐行 JSON 解码。与 Responses 共享业务输出，保留原生停止事件和计量。 */
package researchradar;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.fasterxml.jackson.databind.JsonNode;

/** 只拼接 assistant.content，thinking 永远不进入科研报告。length、错误或 EOF 均为失败。 */
final class OllamaStream {
    private OllamaStream() {}
    static LlmProvider.Output read(InputStream input) throws IOException {
        var lines=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8));
        var text=new StringBuilder();
        for (String line;(line=lines.readLine())!=null;) {
            if (line.isBlank()) continue;
            JsonNode row=PlanHttp.JSON.readTree(line);
            if (row.has("error")) throw new PlanHttp.Failure(PlanResponseError.localReason(row.path("error"),"本地推理失败"));
            if (!row.path("done").isBoolean()) throw new PlanHttp.Failure("Ollama 流格式错误");
            var message=row.path("message");
            if (!"assistant".equals(message.path("role").asText()) || !message.path("content").isTextual())
                throw new PlanHttp.Failure("Ollama 回答格式错误");
            text.append(message.path("content").textValue());
            if (!row.path("done").booleanValue()) continue;
            var usage=new LinkedHashMap<String,Long>();
            for (String name:List.of("prompt_eval_count","prompt_eval_cached_count","eval_count")) {
                var value=row.path(name);
                if (value.isIntegralNumber() && value.canConvertToLong() && value.longValue()>=0) usage.put(name,value.longValue());
            }
            String reason=row.path("done_reason").asText();
            String model=row.path("model").textValue();
            if (model!=null && model.isBlank()) model=null;
            if ("stop".equals(reason) && model!=null && !text.toString().isBlank())
                return new LlmProvider.Output(model,text.toString(),Map.copyOf(usage),"done:stop");
            boolean length="length".equals(reason);
            var failure=new PlanHttp.Failure(length?"本地输出达到上限，请缩小范围":"本地推理没有正常完成");
            failure.terminalEvent=length?"done:length":"done";
            failure.observation=new LlmProvider.Output(model,"",Map.copyOf(usage),failure.terminalEvent);
            throw failure;
        }
        throw new PlanHttp.Failure("本地响应流中断");
    }
}
