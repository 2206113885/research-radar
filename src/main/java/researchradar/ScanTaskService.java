/* Web 任务登记簿：串行接纳一个工作项，业务线程自行运行，查询线程读取完整的最近快照。 */
package researchradar;

import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.NoSuchElementException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** 单个 Spring 容器拥有一个实例。对象锁只保护资格和索引，不包住 HTTP、JDBC 或文件操作。 */
final class ScanTaskService implements AutoCloseable {
    /** 只有持有本对象锁的代码可以增删终态记录，插入顺序即完成顺序。 */
    private final LinkedHashMap<String, ScanStatus> finished = new LinkedHashMap<>();
    /** 固定容量包含终态，活跃项另存。 */
    private final int retention;
    /** 调用者提供工作目录、时钟和数据库扫描业务；后台任务不接触 Servlet 请求。 */
    private final Path directory;
    private final Clock clock;
    private final Consumer<ScanRun> scan;
    /** 唯一工作线程。固定容量队列只用于线程交接，业务资格须先在对象锁内取得。 */
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), Thread.ofPlatform().daemon().name("radar-db-scan").factory());
    /** 任务尚未完成时保留其记录器，读取者只访问其 volatile 快照。 */
    private ScanRun active;
    /** 容器开始关闭后不再接单。 */
    private boolean closed;

    /** @param directory 日志与简报根目录 @param clock 运行时钟 @param retention 最近终态的保留数
     * @param scan 接收预建运行并负责填写真实结果的业务 */
    ScanTaskService(Path directory, Clock clock, int retention, Consumer<ScanRun> scan) {
        if (retention < 1) throw new IllegalArgumentException("至少保留一条终态记录");
        this.directory = directory;
        this.clock = clock;
        this.retention = retention;
        this.scan = scan;
    }

    /** 提交受拒的两种业务原因交给 HTTP 适配器翻译。 */
    static final class Unavailable extends IllegalStateException {
        /** 序列化版本。 */
        private static final long serialVersionUID = 1L;
        /** true 表示服务正在关闭，false 表示已有活跃任务。 */
        final boolean closing;
        /** @param closing 是否永久关闭接纳 */
        Unavailable(boolean closing) { this.closing = closing; }
    }

    /** @return 接受瞬间的不可变快照 @throws Unavailable 忙碌或正在关闭 */
    synchronized ScanStatus submit() {
        retireFinished();
        if (closed || active != null) throw new Unavailable(closed);
        var run = new ScanRun(directory, "web-db-scan", clock, true);
        var accepted = run.status();
        active = run;
        worker.execute(() -> execute(run));
        return accepted;
    }

    /** @param run 已经独占资格的运行；finally 同时处理意外退出和正常归档 */
    private void execute(ScanRun run) {
        try {
            scan.accept(run);
        } catch (RuntimeException failure) {
            // 异常原文可能含驱动参数；仅保留发生阶段及已知副作用。
            run.unexpected();
        } finally {
            synchronized (this) {
                // 若存储尚未从 save 返回，意外退出必须保留提交不确定性。
                if (run.status().endedAt() == null) run.unexpected();
                retireFinished();
            }
        }
    }

    /** 持锁调用。读者第一次看到终态时，下一次提交便能取得资格。 */
    private void retireFinished() {
        if (active == null) return;
        var status = active.status();
        if (status.endedAt() == null) return;
        finished.put(status.runId(), status);
        if (finished.size() > retention) finished.pollFirstEntry();
        active = null;
    }

    /** @param id HTTP 路径中的标识 @return 已安全发布的快照 @throws NoSuchElementException 本实例无记录 */
    synchronized ScanStatus get(String id) {
        retireFinished();
        if (active != null && active.id.equals(id)) return active.status();
        var status = finished.get(id);
        if (status == null) throw new NoSuchElementException();
        return status;
    }

    /** Spring 销毁 Bean 时先封住入口，再给工作线程两秒完成机会并请求中断。
     * 中断仅是请求，实际终态仍由事务调用返回的证据决定。 */
    @Override public void close() {
        synchronized (this) {
            closed = true;
            worker.shutdown();
        }
        try {
            if (worker.awaitTermination(2, TimeUnit.SECONDS)) return;
            interruptWorker();
            worker.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            interruptWorker();
            Thread.currentThread().interrupt();
        }
    }

    /** 已排定但尚未被取走的任务没有开始事务，可按接纳阶段失败归档。 */
    private synchronized void interruptWorker() {
        if (!worker.shutdownNow().isEmpty() && active != null) {
            active.unexpected();
            retireFinished();
        }
    }
}
