/* 配置投影：从实际扫描命令取得来源和词表，只向本机界面公开固定字段。 */
package researchradar;

import java.io.IOException;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 每次读取重新选择有效词表，进程配置、路径和客户端对象均留在服务端。 */
@RestController
final class WebConfigController {
    /** 提供本进程实际使用的来源和词表位置。 */
    private final SourcesScanCommand command;
    /** 与请求过滤器读取同一个启动开关。 */
    private final boolean enabled;

    /** @param command 当前容器使用的采集命令 @param enabled 启动时的写入开关 */
    WebConfigController(SourcesScanCommand command, @Value("${radar.web.scan-enabled:false}") boolean enabled) {
        this.command = command;
        this.enabled = enabled;
    }

    /** @param channel 渠道枚举名 @param pageSize 单页容量 @param maxPages 逻辑页预算 */
    record Source(String channel, int pageSize, int maxPages) {
        /** @param source 正式来源适配器，读取其静态能力不会访问平台 */
        Source(DatasetSource source) { this(source.channel().name(), source.pageSize(), source.maxPages()); }
    }

    /** 词表按生效顺序返回，时间标明单位。模型版本描述启动要求，数据库就绪情况另查 health。
     * @param keywords 有效词表 @param keywordCount 去重后的数量 @param keywordSource BUILTIN 或 LOCAL
     * @param windowHours 滑动窗口小时数 @param sources 启用的来源与分页上限
     * @param requestTimeoutSeconds 单次完整请求时限 @param sourceTimeoutSeconds 每端总时限
     * @param extraAttemptsPerSource 每来源额外尝试总额 @param maxRetriesPerPage 每页最多重试次数
     * @param scanEnabled 本机写开关
     * @param requiredModelVersion 需要的关系格式 */
    record Config(List<String> keywords, int keywordCount, String keywordSource, long windowHours, List<Source> sources,
                  long requestTimeoutSeconds, long sourceTimeoutSeconds, int extraAttemptsPerSource,
                  int maxRetriesPerPage, boolean scanEnabled, int requiredModelVersion) {}

    /** @return 当前生效配置；无效覆盖文件返回明确的固定错误，隐藏内部读取诊断 */
    @GetMapping(value = "/api/v1/config", produces = "application/json")
    ResponseEntity<?> config() {
        try {
            var config = KeywordConfig.load(command.keywordFile());
            var keywords = config.filter().keywords();
            return ResponseEntity.ok(new Config(keywords, keywords.size(), config.bundled() ? "BUILTIN" : "LOCAL",
                    ScanWindow.LENGTH.toHours(), List.of(new Source(command.first()), new Source(command.second())),
                    MetadataHttpClient.REQUEST_TIMEOUT.toSeconds(), RequestBudget.SOURCE_LIMIT.toSeconds(),
                    RequestBudget.EXTRA_ATTEMPTS, RequestBudget.RETRIES_PER_PAGE, enabled, HistoryDatabase.DATASET_MIN_VERSION));
        } catch (IOException invalid) {
            return ResponseEntity.status(503).body(new WebDto.Error("KEYWORDS_UNAVAILABLE", "有效词表无法读取或没有有效关键词"));
        }
    }
}
