/* 普通 OpenAI API 与 DeepSeek 的 BYOK 适配器。每个实例只持有一个厂商的固定端点和后端密钥。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;

/** 模型目录与能力在用户操作后更新，构造和查看设置不会发送密钥或产生网络请求。 */
final class ApiKeyProvider implements LlmProvider.Configured {
    /** 普通 API 支持显式限制输出 Token。会员接口使用自己的字段集合。 */
    static final int OUTPUT_LIMIT = 8192;
    private final ProviderId id;
    private final PlanHttp http;
    /** 启动环境提供的密钥只用于固定端点的请求头。修订号与密钥值无关。 */
    private final String key;
    private final String revision = UUID.randomUUID().toString();
    /** 已验证目录、选择和诊断一起受实例锁保护。 */
    private List<Model> available = List.of();
    private Model selection;
    private boolean verified;
    private String notice = "";

    ApiKeyProvider(ProviderId id, String key, PlanHttp http) {
        if (id != ProviderId.OPENAI && id != ProviderId.DEEPSEEK) throw new IllegalArgumentException("会员凭据须由 OAuth 管理");
        this.id = id;
        this.key = key == null ? "" : key;
        this.http = http;
    }

    @Override public ProviderId id() { return id; }
    @Override public String revision() { return revision; }

    /** 区分环境变量是否存在与目录验证是否通过。指纹只包含公开模型和随机配置修订。 */
    @Override public synchronized Status status() {
        String fingerprint = selection == null ? "" : new Choice(id, revision, selection, "").fingerprint();
        return new Status(verified, verified, false, notice, selection == null ? "" : selection.slug(),
                false, fingerprint, id.label + " 本机配置", !key.isBlank());
    }

    /** 只在构造固定官方请求时附上密钥。提前拒绝非 ASCII 或控制字符，避免异常带出原值。 */
    private HttpRequest.Builder request(String operation, String expected) throws PlanHttp.Failure {
        if (!revision.equals(expected)) throw new PlanHttp.Failure("凭据配置已改变，请重新确认");
        if (key.isBlank()) throw new PlanHttp.Failure("尚未配置 " + id.variable);
        if (!key.chars().allMatch(c -> c >= 33 && c <= 126)) throw new PlanHttp.Failure("API Key 配置格式无效");
        return HttpRequest.newBuilder(id.endpoint(operation)).header("Authorization", "Bearer " + key);
    }

    /** 只接受实际目录返回的 ID。DeepSeek 明示的模态必须允许文本输入与输出。 */
    @Override public synchronized List<Model> models(String expected) throws IOException {
        var call = request("models", expected).GET();
        try {
            var body = http.read(call, 20, PlanHttp.RESPONSE_BYTES, id, PlanHttp.JSON::readTree);
            if (body == null || !body.path("data").isArray()) throw new PlanHttp.Failure("API 模型目录格式错误");
            var models = new ArrayList<Model>();
            for (var row : body.path("data")) {
                String slug = PlanHttp.field(row, "id");
                if (id == ProviderId.DEEPSEEK) {
                    if (!allowsText(row, "input_modalities") || !allowsText(row, "output_modalities")) continue;
                    models.add(new Model(slug, row.path("name").asText(slug), positiveLong(row, "context_window"),
                            positiveInt(row, "max_output_tokens")));
                } else {
                    models.add(new Model(slug, slug));
                }
            }
            available = List.copyOf(models);
            if (selection != null) {
                String previous = selection.slug();
                selection = available.stream().filter(m -> m.slug().equals(previous)).findFirst().orElse(null);
            }
            verified = true;
            notice = "模型目录已验证";
            return available;
        } catch (PlanHttp.Failure failure) {
            clearVerification(failure);
            throw failure;
        }
    }

    /** 当前密钥被拒绝或目录失效时同时清除旧选择，防止界面继续展示过期的验证状态。 */
    private synchronized void clearVerification(PlanHttp.Failure failure) {
        verified = false;
        available = List.of();
        selection = null;
        notice = failure.getMessage();
    }

    /** 模态缺省表示目录未报告，推理能力可以通过已确认的连接测试验证。 */
    private static boolean allowsText(JsonNode row, String field) {
        if (!row.has(field)) return true;
        for (var modality : row.path(field)) if ("text".equals(modality.textValue())) return true;
        return false;
    }

    /** 可选的目录整数必须为正且在 Java 表示范围内，否则显示为未知。 */
    private static Long positiveLong(JsonNode row, String field) {
        var value = row.path(field);
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0 ? value.longValue() : null;
    }

    private static Integer positiveInt(JsonNode row, String field) {
        Long number = positiveLong(row, field);
        return number != null && number <= Integer.MAX_VALUE ? number.intValue() : null;
    }

    /** 选择必须与上次通过当前密钥验证的目录一致，也包括模型报告的预算。 */
    @Override public synchronized void choose(String expected, Model model) throws IOException {
        if (!revision.equals(expected) || !verified || !available.contains(model))
            throw new PlanHttp.Failure("请重新获取当前厂商目录");
        selection = model;
    }

    @Override public synchronized Choice selected() throws IOException {
        if (!verified || selection == null) throw new PlanHttp.Failure("请先验证 API 目录并选择模型");
        return new Choice(id, revision, selection, "");
    }

    /** 从不可变选择构建本次请求。只发纯文本，根据应用与厂商目录共同限制输出。 */
    @Override public Output infer(Choice choice, String instructions, String input) throws IOException {
        if (choice.provider() != id) throw new PlanHttp.Failure("确认的服务商不符");
        int cap = OUTPUT_LIMIT;
        if (choice.target().maxOutputTokens() != null) cap = Math.min(cap, choice.target().maxOutputTokens());
        if (choice.target().contextWindow() != null) cap = (int) Math.min(cap, choice.target().contextWindow());

        var fields = new LinkedHashMap<String, Object>();
        fields.put("model", choice.model());
        fields.put("instructions", instructions);
        // 两家普通 API 均接受单个用户字符串。原样发送已绑定的论文快照或连接测试文本。
        fields.put("input", input);
        fields.put("stream", true);
        fields.put("max_output_tokens", cap);
        if (id == ProviderId.OPENAI) fields.put("store", false);

        byte[] body = PlanHttp.JSON.writeValueAsBytes(fields);
        if (body.length > PlanHttp.INPUT_BYTES) throw new PlanHttp.Failure("输入超过预算，请选择更小页码范围");
        var call = request("responses", choice.revision()).header("Content-Type", "application/json")
                .header("Accept", "text/event-stream").POST(HttpRequest.BodyPublishers.ofByteArray(body));
        try {
            return http.infer(call, id);
        } catch (PlanHttp.Failure failure) {
            if (failure.httpStatus == 401) clearVerification(failure);
            throw failure;
        }
    }
}
