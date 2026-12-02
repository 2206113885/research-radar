/* 历史持久化测试：用独立于窗口的时钟和临时 JSON 验证跨轮读改写。 */
package researchradar;

import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.time.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.DatasetCandidate.Channel.*;

/** 用固定输入检查快照、身份、格式、观察时间及失败恢复。 */
class CandidateHistoryStoreTest {
    /** 每项测试独享目标和锁。 */
    @TempDir Path directory;

    /** @return 同一路径的新实例，避免内存状态掩盖读取失败 */
    private CandidateHistoryStore store() { return new CandidateHistoryStore(directory.resolve("history-v2.json")); }

    /** 构造含多标题、多描述、纳秒时刻、不同精度出版值和关系的候选。 */
    private DatasetCandidate row(DatasetCandidate.Channel channel, String id, String doi, String raw) {
        return new DatasetCandidate(channel, id, doi, List.of("标题", "替代标题"), List.of("说明", "第二段\n中文"),
                PublicationDate.read("Issued", raw), Instant.parse("2020-01-02T01:02:03.000000001Z"),
                "仓储", URI.create("https://example.org/A%2Fb"), "10.2/family", "v1", "01",
                List.of(new DatasetCandidate.VersionRelation("IsVersionOf", "10.2/FAMILY")));
    }

    /** 以指定运行秒数提交整轮观测，每次都重新读盘。 */
    private HistoryComparison save(int second, CandidateGroups.Observation... observations) throws IOException {
        var groups = new CandidateGroups();
        groups.add(List.of(observations));
        return store().save(groups.result(), Clock.fixed(Instant.ofEpochSecond(second), ZoneOffset.UTC));
    }

    /** @return 带本轮命中依据的观察，空参数表示未命中 */
    private CandidateGroups.Observation obs(DatasetCandidate row, String... words) {
        return new CandidateGroups.Observation(row, List.of(words));
    }

    /** 通过值相等逐字段核对嵌套结构，再单独检查平台创建和本机观察时间。 */
    @ParameterizedTest @ValueSource(strings = {"2020", "2020-04", "2020/2021-02", ""})
    void nestedRoundTrip(String raw) throws Exception {
        var row = row(ZENODO, "001", "10.2/A", raw);
        var result = save(10, obs(row, "标题"));
        assertEquals(result.history(), store().load());
        var entry = store().load().candidates().getFirst();
        assertEquals(row, entry.sources().getFirst().snapshots().getFirst());
        assertEquals(Instant.ofEpochSecond(10), entry.firstSeen());
        assertNotEquals(row.created(), entry.firstSeen());
        assertTrue(Files.readString(store().file()).contains("替代标题"));
    }

    /** 同概念不同 DOI、混合新旧、跨源补证、词表变化及回退，逐轮断言计数及时期引用。 */
    @Test void comparesRoundsAndReversions() throws Exception {
        var a = row(ZENODO, "1", "10.2/A", "2020");
        var b = row(ZENODO, "2", "10.2/B", "2021");
        var other = row(DATACITE, "10.2/a", "10.2/a", "2020-04");
        var revised = row(ZENODO, "1", "10.2/A", "2020/2021");
        assertTrue(save(10, obs(a, "词"), obs(b)).changes().getFirst().added());
        var repeat = save(20, obs(a, "另一个词"), obs(a, "另一个词"), obs(b, "词"));
        assertTrue(repeat.changes().getFirst().unchanged());
        assertTrue(repeat.changes().getLast().added());
        var change = save(30, obs(revised, "词"), obs(other)).changes().getFirst();
        assertEquals(1, change.newSources().size());
        assertEquals(1, change.updates().size());
        assertFalse(change.added());
        assertEquals(1, save(40, obs(a, "词")).changes().getFirst().updates().size());
        var history = store().load();
        assertEquals(2, history.candidates().size());
        var entry = history.candidates().getFirst();
        assertEquals(2, entry.sources().size());
        assertEquals(List.of(other), entry.sources().getLast().snapshots());
        var evidence = entry.sources().getFirst();
        assertEquals(List.of(a, revised), evidence.snapshots());
        assertEquals(List.of(List.of(0), List.of(1), List.of(0)), evidence.periods().stream()
                .map(CandidateHistory.Period::snapshots).toList());
        assertEquals(Instant.ofEpochSecond(20), evidence.periods().getFirst().lastSeen());
        assertEquals(Instant.ofEpochSecond(40), entry.lastSeen());
    }

    /** 同批次同来源出现两个不同快照，次轮乱序重复，两者的元数据均未改变。 */
    @Test void handlesSeveralSnapshotsInOneBatch() throws Exception {
        var a = obs(row(ZENODO, "1", "10.2/a", "2020"), "词");
        var b = obs(row(ZENODO, "1", "10.2/a", "2021"), "词");
        save(1, a, b);
        assertTrue(save(2, b, a, a).changes().getFirst().unchanged());
        assertEquals(1, store().load().candidates().getFirst().sources().getFirst().periods().size());
    }

    /** 从缺 DOI 到两个 DOI，未命中的第三组只贡献冲突声明。 */
    @Test void keepsConflictingClaimsAcrossRounds() throws Exception {
        var local = CandidateGroupsResultTest.row("");
        save(1, obs(local, "题"));
        save(2, obs(CandidateGroupsResultTest.row("10.1/A"), "题"));
        save(3, obs(CandidateGroupsResultTest.row("10.1/B")));
        var history = store().load();
        assertEquals(2, history.candidates().size());
        assertEquals(3, history.claims().getFirst().identities().size());
        assertEquals(local, history.candidates().getFirst().sources().getFirst().snapshots().getFirst());
    }

    /** 解析损坏、未知版本、重复属性、缺键和尾随内容均须保护原字节。 */
    @ParameterizedTest @ValueSource(strings = {"{", "null", "{\"schemaVersion\":3}", "{\"schemaVersion\":2}",
            "{\"schemaVersion\":2,\"candidates\":[],\"claims\":[],\"legacy\":[]} {}",
            "{\"schemaVersion\":2,\"candidates\":[],\"claims\":[],\"legacy\":[],\"legacy\":[]}"})
    void protectsInvalidFile(String input) throws Exception {
        Files.writeString(store().file(), input);
        assertThrows(IOException.class, () -> save(2));
        assertEquals(input, Files.readString(store().file()));
    }

    /** 能解析的 JSON 仍可能引用不存在的快照或将文本 ID 改成数值。 */
    @Test void rejectsBrokenReferencesAndTypes() throws Exception {
        save(1, obs(CandidateGroupsResultTest.row("10.1/A"), "词"));
        var tree = DataCiteFixtures.JSON.readTree(store().file().toFile());
        var row = (com.fasterxml.jackson.databind.node.ObjectNode) tree.at("/candidates/0/sources/0/snapshots/0");
        row.put("recordId", 1);
        protectsInvalidFile(tree.toString());
        row.put("recordId", "001");
        ((com.fasterxml.jackson.databind.node.ObjectNode) tree.at("/candidates/0/sources/0/periods/0"))
                .putArray("snapshots").add(5);
        protectsInvalidFile(tree.toString());
    }

    /** 模拟写了一部分才失败，以及关闭临时文件时收到中断，旧字节与线程标志均须保留。 */
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void protectsOriginalOnWriteFailure(boolean cancel) throws Exception {
        save(1, obs(CandidateGroupsResultTest.row(""), "词"));
        byte[] before = Files.readAllBytes(store().file());
        var task = new java.util.concurrent.FutureTask<>(() -> {
            assertThrows(IOException.class, () -> researchradar.store.HistoryFiles.replace(store().file(), staged -> {
                Files.writeString(staged, "部分内容");
                if (cancel) Thread.currentThread().interrupt();
                else throw new IOException("模拟写入异常");
            }));
            return Thread.currentThread().isInterrupted();
        });
        Thread.ofPlatform().start(task);
        assertEquals(cancel, task.get(5, java.util.concurrent.TimeUnit.SECONDS));
        assertArrayEquals(before, Files.readAllBytes(store().file()));
        try (var files = Files.list(directory)) { assertEquals(2, files.count()); }
    }

    /** 导入保留原文件，动态关联仅限唯一声明，后来出现冲突时可撤销。 */
    @Test void importsAndVerifiesLegacyAssociation() throws Exception {
        var file = directory.resolve("datasets.properties");
        String original = "count=1\ndataset.0.id=001\ndataset.0.source=Zenodo\ndataset.0.title=旧题名\n"
                + "dataset.0.description=\ndataset.0.publicationDate=2020-02-01\ndataset.0.link=https://example.org/001\n";
        Files.writeString(file, original);
        assertEquals(1, store().importLegacy(file));
        byte[] first = Files.readAllBytes(store().file());
        assertEquals(0, store().importLegacy(file));
        assertArrayEquals(first, Files.readAllBytes(store().file()));
        assertTrue(store().load().candidates().isEmpty());
        save(10, obs(CandidateGroupsResultTest.row("10.1/A"), "题"));
        assertTrue(list().contains("时间未知 | 关联 10.1/a"));
        save(20, obs(CandidateGroupsResultTest.row("10.1/B")));
        assertTrue(list().contains("身份冲突，无法唯一关联"));
        assertEquals(original, Files.readString(file));
        byte[] beforeFailure = Files.readAllBytes(store().file());
        for (String invalid : List.of("count=1", original.replace("旧题名", "改过的旧题名"))) {
            Files.writeString(file, invalid);
            assertThrows(IOException.class, () -> store().importLegacy(file));
            assertArrayEquals(beforeFailure, Files.readAllBytes(store().file()));
            assertEquals(invalid, Files.readString(file));
        }
    }

    /** 两个都未命中的冲突组只留下声明；显式导入保留转义空格并通过原来源 ID 找到冲突。 */
    @Test void tracksUnselectedConflictWithoutSavingCandidates() throws Exception {
        var a = CandidateGroupsResultTest.row("10.1/A");
        var b = CandidateGroupsResultTest.row("10.1/B");
        var history = save(5, obs(a), obs(b)).history();
        assertTrue(history.candidates().isEmpty());
        assertEquals(2, history.claims().getFirst().identities().size());
        var file = directory.resolve("old.properties");
        Files.writeString(file, "count=1\ndataset.0.source=Zenodo\ndataset.0.id=001\ndataset.0.title=旧题名\n"
                + "dataset.0.description=\\ \\ \ndataset.0.publicationDate=2020-02-01\ndataset.0.link=urn:test\n");
        store().importLegacy(file);
        assertEquals("  ", store().load().legacy().getFirst().description());
        assertTrue(list().contains("身份冲突，无法唯一关联"));
    }

    /** 新版列表首次读取和找不到导入源时，均不得创建任何目录项。 */
    @Test void missingInputsRemainReadOnly() throws Exception {
        assertEquals(CandidateHistory.empty(), store().load());
        assertThrows(IOException.class, () -> store().importLegacy(directory.resolve("missing")));
        try (var paths = Files.list(directory)) { assertEquals(0, paths.count()); }
    }

    /** @return 从磁盘重新生成的列表 */
    private String list() throws IOException {
        var bytes = new ByteArrayOutputStream();
        CandidateHistoryReport.list(store().load(), new PrintStream(bytes));
        return bytes.toString();
    }
}
