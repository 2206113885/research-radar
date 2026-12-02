/* 文件发布模块：两个历史格式共用相同的许可、锁次序和原子替换协议。 */
package researchradar.store;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Semaphore;

/** 协调本地文件读改写。具体格式由持锁方提供，所有写入者须遵守同一协议。 */
public final class HistoryFiles {
    /** 在打开锁通道之前取得，避免同 JVM 竞争者关闭通道而干扰持有者的系统锁。 */
    private static final Semaphore SAVE_PERMIT = new Semaphore(1);

    /** 静态文件操作无需实例。 */
    private HistoryFiles() {}

    /** 表示可能遇到文件错误的一次锁内业务操作。 */
    @FunctionalInterface public interface Update<T> {
        /** @return 成功发布后方可返回的业务结果
         * @throws IOException 任一读写环节失败 */
        T run() throws IOException;
    }

    /** 表示具体格式写入临时文件的方式。 */
    @FunctionalInterface public interface Stage {
        /** @param path 与历史同目录的新临时文件
         * @throws IOException 写入或关闭失败 */
        void write(Path path) throws IOException;
    }

    /** 在持有两层锁时完成整个读改写，竞争者立即收到可重试错误。
     * @param file 绝对历史路径
     * @param update 从磁盘加载最新历史并提交的操作
     * @return 操作的结果
     * @throws IOException 锁冲突、符号链接目标或读写错误 */
    public static <T> T locked(Path file, Update<T> update) throws IOException {
        if (!SAVE_PERMIT.tryAcquire()) throw new IOException("历史文件正在保存，请重试");
        try {
            Files.createDirectories(file.getParent());
            Path lockFile = file.resolveSibling(file.getFileName() + ".lock");
            try (var channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var lock = channel.tryLock()) {
                if (lock == null) throw new IOException("历史文件正在保存，请重试");
                if (Files.isSymbolicLink(file)) throw new IOException("不能保存到符号链接形式的历史文件：" + file);
                return update.run();
            } catch (OverlappingFileLockException busy) {
                throw new IOException("历史文件正在保存，请重试", busy);
            }
        } finally {
            SAVE_PERMIT.release();
        }
    }

    /** 在目标旁边写完并关闭临时文件，移动成功才对读者可见。
     * @param file 历史目标
     * @param stage 完整快照的写入方法
     * @throws IOException 临时文件写入、线程取消或原子移动失败 */
    public static void replace(Path file, Stage stage) throws IOException {
        Path staged = Files.createTempFile(file.getParent(), "datasets-", ".tmp");
        try {
            stage.write(staged);
            if (Thread.currentThread().isInterrupted()) throw new IOException("线程已中断，取消历史保存");
            Files.move(staged, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
