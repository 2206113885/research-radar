/* 模型服务错误分类。根据接收方将 HTTP 或流内失败映射为脱敏的恢复提示。 */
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
    static PlanHttp.Failure http(ProviderId provider,int status,String contentType,String requestId,InputStream raw) throws IOException {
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
        String fallback=provider.local() ? switch(status) {
            case 200 -> "本地流媒体类型与所选协议不符";
            case 401,403 -> "本地服务认证被拒绝，请核对服务端及专属密钥";
            case 404,405 -> "本地模型或协议端点不可用，请核对服务版本";
            case 301,302,303,307,308 -> "本地服务返回重定向，已停止";
            case 503 -> "本地服务忙或尚未就绪";
            default -> "本地服务请求失败，请核对运行状态";
        } : provider!=ProviderId.CHATGPT ? keyHttp(provider,status) : switch(status) {
            case 200 -> "推理响应不是 SSE 流，请检查连接路径";
            case 401 -> "授权未被接受，请核对账户和推理权限";
            case 403 -> "会员访问受限，请核对工作区权限和服务地区";
            case 404 -> "模型或端点不可用，请核对目录和接口地址";
            case 429 -> "请求受到限流，请稍后手动确认";
            case 503 -> "会员服务暂不可用，请保留连接并稍后手动确认";
            default -> "会员服务请求失败";
        };
        var failure=new PlanHttp.Failure(reason(provider,body==null?null:body.path("error"),fallback)+diagnostic);
        failure.httpStatus=status;
        return failure;
    }

    /** API Key 的传输层恢复提示遵循厂商账户计费语义，不把普通 429 当作余额证据。 */
    private static String keyHttp(ProviderId provider,int status) {
        return switch(status) {
            case 200 -> "推理响应不是 SSE 流";
            case 400,422 -> "API 请求参数或模型能力不符，请核对文本 Responses 支持与输入范围";
            case 401 -> "API Key 认证失败，请核对该服务商的密钥";
            case 402 -> provider==ProviderId.DEEPSEEK ? "DeepSeek API 账户额度不足，请查看厂商账户"
                    : "API 计费请求未获接受，请核对组织额度";
            case 403 -> "API 访问受限，请核对账户权限";
            case 404 -> "模型或 API 路径不可用";
            case 429 -> "API 请求受到限流，请稍后手动确认";
            case 500,502,503,504 -> "厂商 API 暂不可用，请稍后手动确认";
            default -> "厂商 API 请求失败";
        };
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

    /** 本地服务常用短句而非错误码。只用文本判别类别，原始错误、路径及内存转储不回显。 */
    static String localReason(JsonNode error,String fallback) {
        if(error==null) return fallback;
        String description=(error.isTextual()?error.asText():error.path("code").asText()+" "+error.path("message").asText())
                .toLowerCase(Locale.ROOT);
        if(description.contains("context") || description.contains("input length") || description.contains("too long"))
            return "超过服务上下文窗口，请缩小输入页码范围";
        if(description.contains("out of memory") || description.contains("requires more system memory")
                || description.contains("allocate memory") || description.contains("insufficient memory"))
            return "本地内存或显存不足，请核对模型和服务配置";
        return fallback;
    }

    /** 普通 OpenAI API 的多个计费拒绝可以共享 HTTP 429，只有结构化 code 能区分受限层级。 */
    private static String openAiBilling(String code,String fallback) {
        return switch(code) {
            case "credit_balance_exhausted" -> "OpenAI API 组织预付额度已用尽，请核对组织账单";
            case "organization_usage_limit_exceeded" -> "已达到 OpenAI 核定的组织用量上限，请核对组织限制";
            case "organization_spend_limit_exceeded" -> "已达到组织支出上限，请核对组织的预算设置";
            case "project_spend_limit_exceeded" -> "已达到项目支出上限，请核对项目的预算设置";
            case "api_key_spend_limit_exceeded" -> "已达到此 API Key 的月度支出上限，请核对密钥的预算设置";
            default -> fallback;
        };
    }

    /** 对匹配的结构化错误给出本地恢复提示；未知错误保留所处 HTTP 或 SSE 阶段。 */
    static String reason(ProviderId provider,JsonNode error,String fallback) {
        if(provider.local()) return localReason(error,fallback);
        if(error==null) return fallback;
        String code=error.path("code").asText("");
        if(provider!=ProviderId.CHATGPT) return switch(code) {
            case "invalid_api_key","authentication_error" -> "API Key 认证失败，请核对该服务商的密钥";
            case "insufficient_quota","insufficient_balance" -> "API 账户额度不足，请核对该服务商的额度";
            case "rate_limit_exceeded" -> "API 请求受到限流，请稍后手动确认";
            case "model_not_found","model_not_supported" -> "模型不可用或不支持文本 Responses，请重新核对目录";
            case "context_length_exceeded" -> "超出模型上下文，请缩小输入范围";
            default -> provider==ProviderId.OPENAI ? openAiBilling(code,fallback) : fallback;
        };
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
