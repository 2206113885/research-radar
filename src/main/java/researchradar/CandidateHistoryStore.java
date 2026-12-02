/* 第二版存储：将候选历史映射为 UTF-8 JSON，在共用的文件锁内比较并发布。 */
package researchradar;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import researchradar.store.DatasetStore;
import researchradar.store.HistoryFiles;

/** 封装第二版文件格式与事务边界。对象仅绑定路径，列表读取不会创建目录或锁。
 * @param file JSON 历史的目标路径 */
record CandidateHistoryStore(Path file) implements HistoryRepository {
    /** 完成配置后只读共享，允许同时读取已发布的快照。 */
    private static final ObjectMapper JSON = mapper();

    /** 将相对路径绑定到启动目录，便于同目录暂存和加锁。 */
    CandidateHistoryStore { file = file.toAbsolutePath(); }

    /** @return 严格读取单一 JSON 值、使用 ISO 时刻字符串的映射器 */
    static ObjectMapper mapper() {
        // 标准库 Instant 按原始纳秒精度序列化。只用现有 Jackson，无需增加日期模块。
        var times = new SimpleModule();
        times.addSerializer(Instant.class, ToStringSerializer.instance);
        times.addDeserializer(Instant.class, new JsonDeserializer<>() {
            /** 把磁盘 ISO 字符串恢复成实际时间点，格式错误交由文件读取层处理。 */
            @Override public Instant deserialize(JsonParser parser, DeserializationContext context) throws IOException {
                return Instant.parse(parser.getText());
            }
        });
        return JsonMapper.builder().addModule(times)
                .enable(com.fasterxml.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                        DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES,
                        DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS).build();
    }

    /** @return 经格式及跨字段约束核验的完整快照
     * @throws IOException 路径存在但不可读、编码损坏或结构不符合第二版 */
    @Override public CandidateHistory load() throws IOException {
        return load(true);
    }

    /** @param allowMissing 扫描允许首次启动，显式迁移要求文件确实存在
     * @return 完整的源历史
     * @throws IOException 文件打不开或不符合 v2 领域格式 */
    CandidateHistory load(boolean allowMissing) throws IOException {
        java.io.Reader reader;
        try {
            reader = Files.newBufferedReader(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException missing) {
            if (Files.isSymbolicLink(file)) throw new IOException("历史文件的符号链接失效：" + file, missing);
            if (!allowMissing) throw missing;
            return CandidateHistory.empty();
        }
        try (reader) {
            return decode(JSON.readTree(reader));
        } catch (IOException | RuntimeException invalid) {
            throw new IOException("候选历史格式错误（" + file + "）：" + invalid.getMessage(), invalid);
        }
    }

    /** 文件与数据库重组的 JSON 共用类型、原文及跨表引用检查。
     * @param tree 单个历史对象
     * @return 通过所有构造不变量的领域对象
     * @throws IOException 结构或原文不符合格式 */
    static CandidateHistory decode(com.fasterxml.jackson.databind.JsonNode tree) throws IOException {
        if (tree == null || !tree.path("schemaVersion").isInt() || tree.path("schemaVersion").intValue() != 2)
            throw new IOException("缺少或未知 schemaVersion");
        var history = JSON.treeToValue(tree, CandidateHistory.class);
        // 禁止 Jackson 把数值 ID、布尔值等悄悄转换成字符串后重新发布。
        if (!tree.equals(JSON.valueToTree(history))) throw new IOException("JSON 字段类型或原文不符合第二版格式");
        return history;
    }

    /** 文件后端沿用原有锁协议，运行记录由扫描命令在提交后发布。 */
    @Override public HistoryComparison save(CandidateGroups.Result result, Clock clock, ScanRun run, ScanWindow window)
            throws IOException {
        return save(result, clock);
    }

    /** 两端成功后，在锁内读到的历史上比较，使用实际运行时钟确认观测。
     * @param result 成功批次的分组快照
     * @param clock 当前运行的时钟
     * @return 原子替换成功的明细
     * @throws IOException 文件损坏、冲突、取消或无法替换 */
    public HistoryComparison save(CandidateGroups.Result result, Clock clock) throws IOException {
        return HistoryFiles.locked(file, () -> {
            var old = load();
            HistoryComparison comparison;
            try {
                comparison = HistoryComparison.compare(old, result, clock.instant());
            } catch (IllegalArgumentException invalid) {
                throw new IOException("无法比较候选历史：" + invalid.getMessage(), invalid);
            }
            publish(comparison.history());
            return comparison;
        });
    }

    /** 显式读取旧六字段文件；已有同身份但内容不同时拒绝覆盖，便于人工核查。
     * @param legacyFile 原历史路径，只读，缺失时报告错误
     * @return 实际导入的六字段记录数
     * @throws IOException 任一文件无效，或保存失败 */
    int importLegacy(Path legacyFile) throws IOException {
        var records = new DatasetStore(legacyFile).readRecords(false);
        return HistoryFiles.locked(file, () -> {
            var old = load();
            var rows = new LinkedHashMap<List<String>, DatasetStore.StoredRecord>();
            for (var row : old.legacy()) rows.put(List.of(row.source(), row.id()), row);
            for (var row : records) {
                var previous = rows.putIfAbsent(List.of(row.source(), row.id()), row);
                if (previous != null && !previous.equals(row)) throw new IOException("旧记录内容冲突：" + row.source() + "[" + row.id() + "]");
            }
            int added = rows.size() - old.legacy().size();
            if (added > 0 || Files.notExists(file))
                publish(new CandidateHistory(2, old.candidates(), old.claims(), List.copyOf(rows.values())));
            return added;
        });
    }

    /** @param history 已通过构造校验的完整快照
     * @throws IOException 序列化、关闭文件或原子替换失败 */
    private void publish(CandidateHistory history) throws IOException {
        HistoryFiles.replace(file, staged -> {
            try (var writer = Files.newBufferedWriter(staged, StandardCharsets.UTF_8)) {
                JSON.writerWithDefaultPrettyPrinter().writeValue(writer, history);
            }
        });
    }
}
