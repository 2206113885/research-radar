/* 会员 Responses 错误协议。HTTP 拒绝和 SSE 失败共用同一份官方错误码解释。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** 只把已知类别、受控参数名与响应外形带出传输层，避免供应商正文进入日志或数据库。 */
final class PlanResponseError {
    private PlanResponseError() {}

    /** HTTP 拒绝的正文与成功流共用截止时间，另外限制诊断采样为 16 KiB。 */
    static PlanHttp.Failure http(int status,String contentType,String requestId,InputStream raw) throws IOException {
        byte[] sample=raw.readNBytes(16_385);
        JsonNode body=null;
        if(sample.length>0 && sample.length<=16_384) {
            try { body=PlanHttp.JSON.readTree(sample); }
            catch(com.fasterxml.jackson.core.JacksonException ignored) { /* 非 JSON 的响应只记录外形。 */ }
        }
        String shape=shape(body,sample);
        String media=contentType.split(";",2)[0].strip().toLowerCase(Locale.ROOT);
        media=switch(media) {
            case "application/json","text/html","text/plain","text/event-stream","application/octet-stream" -> media;
            case "" -> "缺失";
            default -> "其他";
        };
        // 自由文本 detail、message、自定义媒体类型与任意响应头均不回显。
        String diagnostic="（HTTP "+status+"，媒体类型 "+media+"，"+shape+
                (requestId.matches("req_[A-Za-z0-9_-]{8,80}")?"，请求编号 "+requestId:"")+"）";
        String reason=reason(body==null?null:body.path("error"),switch(status) {
            case 200 -> "推理响应不是 SSE 流，请检查连接路径";
            case 401 -> "授权未被接受，请核对账户和推理权限";
            case 403 -> "会员访问受限，请核对工作区权限和服务地区";
            case 404 -> "模型或端点不可用，请核对目录和接口地址";
            case 429 -> "请求受到限流，请稍后手动确认";
            case 503 -> "会员服务暂不可用，请保留连接并稍后手动确认";
            default -> "会员服务请求失败";
        });
        return new PlanHttp.Failure(reason+diagnostic);
    }

    /** 只描述采样外形。即使服务把自由文本放进 detail，也不能据此推断额度或账户状态。 */
    private static String shape(JsonNode body,byte[] sample) {
        if(body!=null) {
            if(body.has("error")) return "error";
            return body.has("detail")?"detail":"JSON";
        }
        String prefix=new String(sample,0,Math.min(sample.length,100),StandardCharsets.UTF_8).stripLeading();
        if(prefix.startsWith("data:") || prefix.startsWith("event:")) return "SSE 前缀";
        if(sample.length==0) return "空正文";
        return sample.length>16_384?"超过诊断预算":"其他正文";
    }

    /** 对匹配的结构化错误给出本地恢复提示；未知错误保留所处 HTTP 或 SSE 阶段。 */
    static String reason(JsonNode error,String fallback) {
        if(error==null) return fallback;
        String code=error.path("code").asText("");
        String hint=switch(code) {
            case "subscription_sharing_usage_limit_exceeded","usage_limit_reached" ->
                    "已达到本次会员用量限制，请暂停请求并查看 ChatGPT 设置中的用量";
            case "subscription_sharing_usage_unavailable" -> "暂时无法核对会员用量，请保留连接并稍后手动确认";
            case "subscription_sharing_user_unavailable" -> "账户或工作区信息暂不可用，请稍后手动确认";
            case "subscription_sharing_user_not_eligible" -> "账户或工作区不具备会员共享资格，请核对套餐及策略";
            case "subscription_sharing_route_not_supported" -> "会员请求路由不受支持，请核对方法和端点";
            case "subscription_sharing_unsupported_capability" -> "会员请求包含不支持的功能，请核对参数"+parameter(error);
            case "subscription_sharing_invalid_user","invalid_api_key","invalid_token" ->
                    "授权验证失败，请核对账户与授权状态，确认授权失效后重新登录";
            case "chatpass_v2_scope_not_authorized","chatpass_v2_invalid_authorization_context" ->
                    "推理授权范围不符，请核对客户端及已授予权限";
            case "model_not_found" -> "模型不可用，请重新查看账户目录";
            case "rate_limit_exceeded" -> "请求受到限流，请稍后手动确认";
            case "insufficient_quota" -> "服务报告配额不足，请核对当前账户用量";
            default -> null;
        };
        return hint==null?fallback:hint+" ["+code+"]";
    }

    /** 仅显示固定协议字段；未知参数可能来自用户输入。 */
    private static String parameter(JsonNode error) {
        return switch(error.path("param").asText("")) {
            case "model","tools","input","service_tier","instructions","stream","store" -> " "+error.get("param").textValue();
            default -> "";
        };
    }
}
