/*
 * 领域模型模块：为 Main 管理多条 Dataset 记录。DatasetCatalogTest 检查添加和读取的约定。
 */
package researchradar.model;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 表示一次运行中的数据集目录。目录持有 Dataset 引用，负责记录的顺序与数量。
 * 这种组合让 Dataset 专注于单条记录的字段，调用方通过目录的公开方法管理多条记录。
 */
public final class DatasetCatalog {
    /** 联合业务身份的两个分量按原文比较。record 自动生成逐字段比较和散列方法。
     * @param source 来源名称
     * @param id 来源内部标识
     */
    private record Identity(String source, String id) {}

    /** 键用于判重，值保留首次记录；LinkedHashMap 的值按首次插入顺序遍历。 */
    private final Map<Identity, Dataset> datasets = new LinkedHashMap<>();

    /** 创建空目录。字段初始化时，每个目录实例都会得到独立的 LinkedHashMap，按首次插入顺序保存记录。 */
    public DatasetCatalog() {
    }

    /**
     * 仅在业务身份首次出现时追加到末尾。
     * @param dataset 要加入目录的数据集
     * @return 首次加入返回 true，来源和 ID 都已存在时返回 false
     * @throws NullPointerException 传入 null 时抛出，此次添加不会改变目录
     */
    public boolean add(Dataset dataset) {
        Objects.requireNonNull(dataset, "dataset 不能为空");
        // 目录只存非空对象，因此 putIfAbsent 返回 null 可以准确表示首次加入。
        Identity identity = new Identity(dataset.getSource(), dataset.getId());
        return datasets.putIfAbsent(identity, dataset) == null;
    }

    /**
     * 读取调用时目录内的全部记录，顺序与添加顺序一致。
     * @return 不可修改的列表快照；后续添加不会改变这个返回值
     */
    public List<Dataset> getDatasets() {
        // copyOf 将列表结构与内部映射隔开。元素共用引用是安全的，因为 Dataset 不可变。
        return List.copyOf(datasets.values());
    }

    /**
     * 读取当前记录总数，直接以映射的键值对数为准。
     * @return 已成功加入目录的记录数，空目录返回 0
     */
    public int size() {
        return datasets.size();
    }
}
