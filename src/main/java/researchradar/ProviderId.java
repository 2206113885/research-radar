/* 五种推理服务的封闭清单。端点与凭据配置属于后端，客户端只能选择清单中的服务。 */
package researchradar;

import java.net.URI;

/** 枚举将接收方、计费说明、厂商根路径与专属环境变量绑定；ChatGPT 与普通 API 单独标识。 */
enum ProviderId {
    CHATGPT("ChatGPT","OAuth","OpenAI","ChatGPT 套餐用量","https://api.openai.com/v1/",""),
    OPENAI("OpenAI API","API Key","OpenAI","OpenAI API 组织额度","https://api.openai.com/v1/","RADAR_OPENAI_API_KEY"),
    DEEPSEEK("DeepSeek API","API Key","DeepSeek","DeepSeek API 账户额度","https://api.deepseek.com/","RADAR_DEEPSEEK_API_KEY"),
    OLLAMA("Ollama","无需密钥","Ollama","本机或转发服务的计算资源",null,""),
    VLLM("vLLM","可选 API Key","vLLM","自建推理服务计算资源",null,"RADAR_VLLM_API_KEY");

    final String label,auth,recipient,billing,variable;
    private final URI base;
    ProviderId(String label,String auth,String recipient,String billing,String base,String variable) {
        this.label=label; this.auth=auth; this.recipient=recipient; this.billing=billing;
        this.base=base==null?null:URI.create(base); this.variable=variable;
    }

    /** 本地端点单独校验，协议随服务身份确定，后台不会协商或切换。 */
    boolean local() { return this==OLLAMA || this==VLLM; }
    String protocol() { return this==OLLAMA?"Ollama Chat (NDJSON)":"Responses (SSE)"; }

    /** 调用方只能请求目录或推理。模型 ID 和页面提供的数据均不参与地址拼接。 */
    URI endpoint(String operation) {
        if(local() || !operation.equals("models") && !operation.equals("responses")) throw new IllegalArgumentException("模型服务端点无效");
        return base.resolve(operation);
    }
}
