/*
 * 本地历史兼容测试：用独立写出的旧格式文件验证 Dataset、DatasetStore 与真实列表命令。
 * JUnit 给每个用例分配临时目录，读写路径与项目历史隔离。
 */
package researchradar.store;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import researchradar.model.Dataset;
import static org.junit.jupiter.api.Assertions.*;

/** 从文件内容、重建的对象和命令行三个位置核对可选描述。 */
class DatasetDescriptionStoreTest {
    /** V0.1.2 可读取的六键历史，值中用 Properties 的转义表示正文里的换行。 */
    private static final String LEGACY = """
            count=1
            dataset.0.id=007
            dataset.0.title=旧样本
            dataset.0.description=历史原文\\n第二行
            dataset.0.source=Zenodo
            dataset.0.publicationDate=2024-02-29
            dataset.0.link=https://zenodo.example/records/007
            """;

    /** 先读取旧文件，再合并无描述记录和两种重复，最后用独立的 Properties 读取器及 JVM 核对。
     * @param directory JUnit 创建的临时工作目录
     * @throws Exception 临时文件读写或列表命令执行失败 */
    @Test
    void roundTripsMissingDescriptionsAlongsideLegacyHistory(@TempDir Path directory) throws Exception {
        Path file = Files.createDirectories(directory.resolve("data")).resolve("datasets.properties");
        Files.writeString(file, LEGACY);
        DatasetStore store = new DatasetStore(file);
        Dataset old = store.load().getDatasets().getFirst();
        assertEquals("历史原文\n第二行", old.getDescription());
        assertEquals(LEGACY, Files.readString(file), "读取旧格式本身应保留文件原文");

        Dataset oldAgain = new Dataset("007", "后来版本", null, old.getSource(), old.getPublicationDate(), old.getLink());
        Dataset fresh = new Dataset("008", "新样本", "　", old.getSource(), old.getPublicationDate(),
                URI.create("https://zenodo.example/records/008"));
        Dataset freshAgain = new Dataset("008", "再次出现", "后来补充", fresh.getSource(), fresh.getPublicationDate(),
                fresh.getLink());
        var saved = store.mergeAndSave(List.of(oldAgain, fresh, freshAgain));
        assertEquals(List.of(fresh), saved.newDatasets());
        assertEquals(2, saved.duplicates());
        assertEquals(2, saved.total());

        // getProperty 对缺键返回 null，对有键无值返回 ""。同时核对属性总数，能发现新增的持久化标志。
        Properties disk = new Properties();
        try (var input = Files.newBufferedReader(file)) {
            disk.load(input);
        }
        assertEquals(13, disk.size());
        assertEquals("历史原文\n第二行", disk.getProperty("dataset.0.description"));
        assertEquals("", disk.getProperty("dataset.1.description"));
        List<Dataset> restored = new DatasetStore(file).load().getDatasets();
        assertEquals(List.of("007", "008"), restored.stream().map(Dataset::getId).toList());
        assertEquals(List.of("历史原文\n第二行", ""), restored.stream().map(Dataset::getDescription).toList());
        assertFalse(restored.getLast().hasDescription());
        assertTrue(DatasetStoreTest.cli(directory, 0, "--list-saved").lines().toList().contains("描述：未提供"));
    }

    /** 只删去 description 这一行。直接读取和带锁合并都应指出缺键，保存尝试应保留原字节。
     * @param directory JUnit 创建的临时目录
     * @throws IOException 准备或复查临时文件失败 */
    @Test
    void missingDescriptionKeyStillMeansCorruptHistory(@TempDir Path directory) throws IOException {
        Path file = directory.resolve("datasets.properties");
        Files.writeString(file, LEGACY.replace("dataset.0.description=历史原文\\n第二行\n", ""));
        byte[] before = Files.readAllBytes(file);
        DatasetStore store = new DatasetStore(file);
        String diagnosis = "缺少字段 dataset.0.description";
        assertTrue(assertThrows(IOException.class, store::load).getMessage().contains(diagnosis));
        assertTrue(assertThrows(IOException.class, () -> store.mergeAndSave(List.of())).getMessage().contains(diagnosis));
        assertArrayEquals(before, Files.readAllBytes(file));
    }
}
