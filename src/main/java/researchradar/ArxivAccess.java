/* arXiv 访问边界。所有使用本机同一用户身份的论文请求共用两层许可与请求间隔。 */
package researchradar;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.concurrent.Semaphore;

/** JVM 内先决定唯一持有者，系统文件锁再协调其他 JVM。锁文件固定保留。 */
final class ArxivAccess {
    /** 全进程共用，竞争失败时连第二个文件通道也不会打开。 */
    private static final Semaphore PERMIT = new Semaphore(1);
    /** 首页、翻页与重试均从上一响应结束后至少等三秒。 */
    private static final Duration INTERVAL = Duration.ofSeconds(3);

    /** 元数据与全文下载在不同工作目录中也锁住同一文件。 */
    static final Path DEFAULT_LOCK = Path.of(System.getProperty("user.home"), ".research-radar-arxiv.lock");

    /** 将服务器要求的下一次允许时间保存在锁文件旁，跨进程和重启生效。调用者持有锁。 */
    static void defer(Path path, String header) throws IOException {
        var now = java.time.Instant.now();
        var delay = RequestBudget.retryDelay(header, now);
        if (delay.isPositive()) {
            long until = now.getEpochSecond() + Math.min(delay.getSeconds(), Long.MAX_VALUE - now.getEpochSecond());
            // POSIX 文件锁要求持锁期间不能另开并关闭同文件通道，冷却证据使用独立邻文件。
            java.nio.file.Files.writeString(path.resolveSibling(path.getFileName() + ".until"), Long.toString(until),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        }
    }

    private ArxivAccess() {}

    /** 当前一轮的网络工作；返回前必须已收齐或取消最后一个响应。 */
    interface Work<T> {
        T run() throws IOException;
    }

    /** @param path 固定文件锁位置 @param work 独占期间运行的操作
     * @return 完整操作的结果 @throws IOException 竞争失败或内部操作失败 */
    static <T> T locked(Path path, Work<T> work) throws IOException {
        if (!PERMIT.tryAcquire()) throw new IOException("本 JVM 已有论文采集占用连接");
        try (var channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS); var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("另一进程的论文扫描正在进行");
            var cooldown = path.resolveSibling(path.getFileName() + ".until");
            if (java.nio.file.Files.exists(cooldown)) {
                long until = Long.parseLong(java.nio.file.Files.readString(cooldown));
                if (until >= java.time.Instant.now().getEpochSecond()) throw new IOException("arXiv 要求等待 Retry-After");
            }
            return work.run();
        } catch (OverlappingFileLockException busy) {
            throw new IOException("本 JVM 的论文锁已被占用", busy);
        } finally {
            // try-with-resources 已按反序释放文件锁并关闭通道，下一持有者现在才可打开文件。
            PERMIT.release();
        }
    }

    /** 每一次 GET 前调用，包括新进程取得锁后的第一次；等待占用本轮总预算。 */
    static void awaitInterval(RequestBudget budget) throws IOException {
        if (budget.remaining().compareTo(INTERVAL) <= 0) throw new IOException("限速等待超过总时限");
        try { Thread.sleep(INTERVAL); }
        catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            throw new IOException("论文采集等待中断", stop);
        }
    }
}
