/* 后端本地推理的地址边界。网络输入不会参与端点拼接或 DNS 解析。 */
package researchradar;

import java.net.URI;
import java.net.http.HttpRequest;

/** 对规范十进制 IPv4 回环、显式端口与固定 API 路径做白名单核验。 */
record LocalEndpoint(ProviderId provider, URI base) {
    LocalEndpoint {
        if (!provider.local() || base == null || !base.toString().matches(
                "http://127(?:\\.(?:0|[1-9][0-9]{0,2})){3}:[1-9][0-9]{0,4}/v1/?")
                || base.getHost() == null || base.getPort() < 1 || base.getPort() > 65535)
            throw new IllegalArgumentException("本地推理地址无效");
        // URI 的十进制 IPv4 解析拒绝超过 255 的段，显式再次核对各段的数值范围。
        for (String part : base.getHost().split("\\."))
            if (Integer.parseInt(part) > 255) throw new IllegalArgumentException("回环地址无效");
        base = base.resolve("/v1/");
    }

    /** 空缺配置使用服务自己的默认端口。显式无效值由设置页报告，不能回退至其他地址。 */
    static LocalEndpoint parse(ProviderId id, String address) {
        String fallback = id == ProviderId.OLLAMA ? "http://127.0.0.1:11434/v1/" : "http://127.0.0.1:8000/v1/";
        return new LocalEndpoint(id, URI.create(address == null ? fallback : address));
    }

    /** 确认界面与发送守卫共用准确的推理路径，目录前缀可以与推理路径不同。 */
    URI inference() { return base.resolve(provider==ProviderId.OLLAMA?"/api/chat":"responses"); }

    /** 请求必须仍然匹配构造时的本地连接。Ollama 原生 Chat 保留禁截断和真实停止原因。 */
    void verify(HttpRequest call) throws PlanHttp.Failure {
        boolean ollama = provider == ProviderId.OLLAMA;
        boolean allowed = switch (call.method()) {
            case "GET" -> call.uri().equals(base.resolve("models")) || ollama &&
                    (call.uri().equals(base.resolve("/api/ps")) || call.uri().equals(base.resolve("/api/version")));
            case "POST" -> call.uri().equals(inference());
            default -> false;
        };
        if (!allowed || ollama && call.headers().firstValue("Authorization").isPresent())
            throw new PlanHttp.Failure("本地服务请求超出固定连接范围");
    }
}
