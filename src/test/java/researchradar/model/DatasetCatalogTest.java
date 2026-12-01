/*
 * 领域模型模块的目录测试：通过 DatasetCatalog 的公开方法观察顺序、数量和集合封装。
 */
package researchradar.model;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;

/** 用少量不可变的 Dataset 作为输入，检查目录经历添加、读取和失败操作后的状态。 */
public final class DatasetCatalogTest {
    /** 测试通过静态入口运行，无须创建测试对象。 */
    private DatasetCatalogTest() {
    }

    /**
     * 分别运行正常添加、拒绝空引用和快照保护用例。
     * @param args JVM 传入的参数，测试数据在用例内构造
     * @throws AssertionError 任一公开行为未达到预期时抛出
     */
    public static void main(String[] args) {
        testAdditionOrderAndSize();
        testRejectNull();
        testSnapshot();
        System.out.println("DatasetCatalogTest 通过（空目录、添加、顺序、数量、拒绝 null、快照保护）");
    }

    /**
     * 从空目录逐条追加，检查每一步的数量与内容；刻意按 ID 逆序添加以识别擅自排序。
     * @throws AssertionError 任一阶段的数量、记录或顺序错误时抛出
     */
    private static void testAdditionOrderAndSize() {
        DatasetCatalog catalog = new DatasetCatalog();
        Dataset first = record("B");
        Dataset second = record("A");
        checkContents(catalog, List.of());
        catalog.add(first);
        checkContents(catalog, List.of(first));
        catalog.add(second);
        checkContents(catalog, List.of(first, second));
    }

    /**
     * 在已有记录的目录上添加 null，要求操作抛出约定异常，且原记录仍在原位。
     * @throws AssertionError 接受了空引用或失败后目录内容改变时抛出
     */
    private static void testRejectNull() {
        DatasetCatalog catalog = new DatasetCatalog();
        Dataset first = record("A");
        catalog.add(first);
        try {
            catalog.add(null);
            throw new AssertionError("添加 null 应当抛出 NullPointerException");
        } catch (NullPointerException expected) {
            // 只捕获期望类型；其他异常直接导致测试失败。再次读取可发现先修改后报错的实现。
            checkContents(catalog, List.of(first));
        }
    }

    /**
     * 尝试从外部清空已取出的列表，再向目录追加记录，检查两侧的结构隔离。
     * @throws AssertionError 外部写入成功、内部状态受损或旧快照随目录增长时抛出
     */
    private static void testSnapshot() {
        DatasetCatalog catalog = new DatasetCatalog();
        Dataset first = record("A");
        Dataset second = record("B");
        catalog.add(first);
        List<Dataset> snapshot = catalog.getDatasets();
        try {
            snapshot.clear();
            throw new AssertionError("快照允许外部清空记录");
        } catch (UnsupportedOperationException expected) {
            // 不可修改列表拒绝 clear；还要从目录重新读取，以验证内部元素仍然存在。
            checkContents(catalog, List.of(first));
        }
        catalog.add(second);
        checkContents(catalog, List.of(first, second));
        if (!snapshot.equals(List.of(first))) {
            throw new AssertionError("取出的快照应只包含当时的记录");
        }
    }

    /**
     * 用不同 ID 创建合法输入，使目录测试可以专注于记录之间的顺序。
     * @param id 本用例使用的记录标识
     * @return 一条独立构造的模拟记录
     */
    private static Dataset record(String id) {
        return new Dataset(id, "测试标题", "测试描述", "模拟来源",
                LocalDate.of(2026, 12, 1), URI.create("https://example.org/test"));
    }

    /**
     * 从公开方法独立读取数量与列表。List.equals 按位置比较对应元素。
     * Dataset 沿用 Object 的相等规则，因此这里也验证取回的是原先加入的对象。
     * @param catalog 待检查的目录
     * @param expected 按预期顺序排列的记录
     * @throws AssertionError 数量或任一位置上的记录与预期不符时抛出
     */
    private static void checkContents(DatasetCatalog catalog, List<Dataset> expected) {
        if (catalog.size() != expected.size()) {
            throw new AssertionError("目录数量应为 " + expected.size() + "，实际为 " + catalog.size());
        }
        if (!expected.equals(catalog.getDatasets())) {
            throw new AssertionError("目录中的对象或顺序与预期不符");
        }
    }
}
