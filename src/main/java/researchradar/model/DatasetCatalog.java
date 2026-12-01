/*
 * 领域模型模块：为 Main 管理多条 Dataset 记录。DatasetCatalogTest 检查添加和读取的约定。
 */
package researchradar.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 表示一次运行中的数据集目录。目录持有 Dataset 引用，负责记录的顺序与数量。
 * 这种组合让 Dataset 专注于单条记录的字段，调用方通过目录的公开方法管理多条记录。
 */
public final class DatasetCatalog {
    /** 按添加顺序保存记录。字段用 List 表达所需操作，由可增长的 ArrayList 保存元素。 */
    private final List<Dataset> datasets = new ArrayList<>();

    /** 创建空目录。字段初始化时，每个目录实例都会得到自己的列表。 */
    public DatasetCatalog() {
    }

    /**
     * 将已有记录追加到末尾，已有元素的位置保持不变。
     * @param dataset 要加入目录的数据集
     * @throws NullPointerException 传入 null 时抛出，此次添加不会改变目录
     */
    public void add(Dataset dataset) {
        // Java 先求出方法参数的值，因此空值检查成功之后才会执行 add。
        datasets.add(Objects.requireNonNull(dataset, "dataset 不能为空"));
    }

    /**
     * 读取调用时目录内的全部记录，顺序与添加顺序一致。
     * @return 不可修改的列表快照；后续添加不会改变这个返回值
     */
    public List<Dataset> getDatasets() {
        // copyOf 将列表结构与内部可变列表隔开。元素共用引用是安全的，因为 Dataset 不可变。
        return List.copyOf(datasets);
    }

    /**
     * 读取当前记录总数，直接以列表的元素个数为准。
     * @return 已成功加入目录的记录数，空目录返回 0
     */
    public int size() {
        return datasets.size();
    }
}
