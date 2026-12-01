/*
 * 本地存储模块：Main 把发现的记录交给 DatasetStore，后者在文件与 DatasetCatalog 之间转换。
 * DatasetStoreTest 在临时目录验证格式、合并、错误传播和替换失败后的历史数据。
 */
package researchradar.store;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import researchradar.model.Dataset;
import researchradar.model.DatasetCatalog;

/** 管理一个历史文件。存储对象封装路径、文件格式与替换过程，业务身份判断复用目录。 */
public final class DatasetStore {
    /** 使用绝对路径，确保相邻的临时文件和锁文件始终与历史文件位于同一目录。 */
    private final Path file;

    /**
     * 保存成功后交给入口的计数，三个值对应同一次合并。
     * @param added 本批首次加入的记录数
     * @param duplicates 本批已在历史或本批较早位置出现的记录数
     * @param total 合并后的目录大小
     */
    public record SaveResult(int added, int duplicates, int total) {}

    /**
     * 绑定历史文件的位置。单纯构造对象不会触发文件读写。
     * @param file 历史文件的路径，调用方须指定文件名
     * @throws NullPointerException 路径为空引用时抛出
     * @throws IllegalArgumentException 路径指向文件系统根目录时抛出
     */
    public DatasetStore(Path file) {
        this.file = Objects.requireNonNull(file, "历史文件路径不能为空").toAbsolutePath();
        if (this.file.getFileName() == null) {
            throw new IllegalArgumentException("历史文件路径须包含文件名");
        }
    }

    /**
     * 读取一个完整目录；仅在打开文件确实报告路径不存在时返回空历史。
     * @return 按首次发现顺序重建的独立目录
     * @throws IOException 路径不可读、字符无效、字段损坏或历史身份重复
     */
    public DatasetCatalog load() throws IOException {
        Reader input;
        try {
            input = Files.newBufferedReader(file, StandardCharsets.UTF_8);
        } catch (NoSuchFileException missing) {
            // 悬空链接也是已有目录项；把它当作新文件会在下次移动时覆盖链接本身。
            if (Files.isSymbolicLink(file)) {
                throw new IOException("历史文件的符号链接失效：" + file, missing);
            }
            return new DatasetCatalog();
        }

        // load 通过 put 收集解码后的键值；普通 Properties 会悄悄用后一个值覆盖同名键。
        Properties fields = new Properties() {
            /**
             * 在 Properties 解码一个属性时检查键是否已出现。
             * @param key 解码后的属性名
             * @param value 解码后的属性值
             * @return 新键原先没有值，返回 null
             * @throws IllegalArgumentException 同一个键出现两次
             */
            @Override
            public synchronized Object put(Object key, Object value) {
                if (containsKey(key)) {
                    throw new IllegalArgumentException("重复属性：" + key);
                }
                return super.put(key, value);
            }
        };
        try (input) {
            fields.load(input);
            int count = Integer.parseInt(required(fields, "count"));
            if (count < 0) {
                throw new IllegalArgumentException("count 不能为负数");
            }
            DatasetCatalog catalog = new DatasetCatalog();
            // Properties 无顺序承诺；文件中的数字下标才是保存时的插入次序。
            for (int i = 0; i < count; i++) {
                String prefix = "dataset." + i + ".";
                Dataset record = new Dataset(required(fields, prefix + "id"), required(fields, prefix + "title"),
                        required(fields, prefix + "description"), required(fields, prefix + "source"),
                        LocalDate.parse(required(fields, prefix + "publicationDate")),
                        URI.create(required(fields, prefix + "link")));
                if (!catalog.add(record)) {
                    throw new IllegalArgumentException(prefix + "来源与 ID 重复");
                }
            }
            // 读齐必填字段后检查多余字段，防止 count 被改小导致重新保存时丢掉尾部记录。
            if (fields.size() != 1L + 6L * count) {
                throw new IllegalArgumentException("存在 count 或六项字段无法解释的属性");
            }
            return catalog;
        } catch (IllegalArgumentException | DateTimeParseException invalid) {
            throw new IOException("历史文件格式错误：" + invalid.getMessage(), invalid);
        }
    }

    /**
     * 取出必填字段并保留其原文。
     * @param fields 已解码的属性表
     * @param key 完整属性名
     * @return 对应字段的原始文本
     * @throws IllegalArgumentException 找不到指定属性时抛出
     */
    private static String required(Properties fields, String key) {
        String value = fields.getProperty(key);
        if (value == null) {
            throw new IllegalArgumentException("缺少字段 " + key);
        }
        return value;
    }

    /**
     * 在同一把文件锁内加载历史、按顺序合并本批记录并保存，使两个写入者无法覆盖彼此的发现。
     * @param discoveries 按发现顺序排列的本批记录，列表及元素须非 null
     * @return 替换成功后的计数
     * @throws IOException 历史损坏、另一个写入者持锁或任何文件操作失败
     * @throws NullPointerException 列表或元素为空引用
     */
    public SaveResult mergeAndSave(List<Dataset> discoveries) throws IOException {
        Objects.requireNonNull(discoveries, "待合并的列表不能为空");
        Files.createDirectories(file.getParent());
        // 历史文件每次保存都会被替换，所以锁固定在另一文件上。通道关闭时锁释放，锁文件保留。
        Path lockFile = file.resolveSibling(file.getFileName() + ".lock");
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock lock = channel.tryLock()) {
            if (lock == null) {
                throw new IOException("历史文件正在保存，请重试");
            }
            DatasetCatalog catalog = load();
            int added = 0;
            for (Dataset dataset : discoveries) {
                if (catalog.add(dataset)) {
                    added++;
                }
            }
            write(catalog);
            return new SaveResult(added, discoveries.size() - added, catalog.size());
        } catch (OverlappingFileLockException busy) {
            // 同一 JVM 已持锁时，tryLock 抛异常；另一进程持锁则返回 null。
            throw new IOException("历史文件正在保存，请重试", busy);
        }
    }

    /**
     * 将完整快照写入同目录临时文件，关闭字符流之后再原子替换目标。
     * @param catalog 已校验并合并完成的目录
     * @throws IOException 编码、写入、关闭或原子替换失败
     */
    private void write(DatasetCatalog catalog) throws IOException {
        Properties fields = new Properties();
        fields.setProperty("count", Integer.toString(catalog.size()));
        int index = 0;
        for (Dataset dataset : catalog.getDatasets()) {
            String prefix = "dataset." + index + ".";
            fields.setProperty(prefix + "id", dataset.getId());
            fields.setProperty(prefix + "title", dataset.getTitle());
            fields.setProperty(prefix + "description", dataset.getDescription());
            fields.setProperty(prefix + "source", dataset.getSource());
            fields.setProperty(prefix + "publicationDate", dataset.getPublicationDate().toString());
            fields.setProperty(prefix + "link", dataset.getLink().toString());
            index++;
        }

        Path staged = Files.createTempFile(file.getParent(), "datasets-", ".tmp");
        try {
            // close 还可能刷新缓冲区并报告编码或磁盘错误，必须在 move 前完成。
            try (Writer writer = Files.newBufferedWriter(staged, StandardCharsets.UTF_8)) {
                fields.store(writer, "Research Radar");
            }
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            // 成功移动后旧路径已消失；失败时只清理临时文件，历史文件没有被主动截断。
            Files.deleteIfExists(staged);
        }
    }
}
