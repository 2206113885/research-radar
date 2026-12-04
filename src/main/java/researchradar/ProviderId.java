/* 三种计费身份的封闭清单。端点与凭据配置属于后端，客户端只能选择清单中的服务。 */
package researchradar;

import java.net.URI;

/** 枚举将接收方、计费说明、厂商根路径与专属环境变量绑定；ChatGPT 与普通 API 单独标识。 */
enum ProviderId {
    CHATGPT("ChatGPT","OAuth","OpenAI","ChatGPT 套餐用量","https://api.openai.com/v1/",""),
    OPENAI("OpenAI API","API Key","OpenAI","OpenAI API 组织额度","https://api.openai.com/v1/","RADAR_OPENAI_API_KEY"),
    DEEPSEEK("DeepSeek API","API Key","DeepSeek","DeepSeek API 账户额度","https://api.deepseek.com/","RADAR_DEEPSEEK_API_KEY");

    final String label,auth,recipient,billing,variable;
    private final URI base;
    ProviderId(String label,String auth,String recipient,String billing,String base,String variable) {
        this.label=label; this.auth=auth; this.recipient=recipient; this.billing=billing;
        this.base=URI.create(base); this.variable=variable;
    }

    /** 调用方只能请求目录或推理。模型 ID 和页面提供的数据均不参与地址拼接。 */
    URI endpoint(String operation) {
        if(!operation.equals("models") && !operation.equals("responses")) throw new IllegalArgumentException("模型服务端点无效");
        return base.resolve(operation);
    }
}
