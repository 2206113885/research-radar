/* Web 任务登记簿：串行接纳一个工作项，业务线程自行运行，查询线程读取完整的最近快照。 */
package researchradar;

import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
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
    /** 工作台共用的唯一采集许可。 */
    private final ScanAdmission admission;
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
        this(directory, clock, retention, new ScanAdmission(), scan);
    }

    /** 工作台装配额外共享许可，原有状态机独立运行。 */
    ScanTaskService(Path directory, Clock clock, int retention, ScanAdmission admission, Consumer<ScanRun> scan) {
        if (retention < 1) throw new IllegalArgumentException("至少保留一条终态记录");
        this.directory = directory;
        this.clock = clock;
        this.retention = retention;
        this.scan = scan;
        this.admission = admission;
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
        if (closed || active != null || !admission.tryAcquire()) throw new Unavailable(closed);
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
                admission.release();
            }
        }
    }

    /** 持锁读取一次快照，已结束则归档并释放接纳资格。
     * @return 同一时点的活跃状态，没有活跃任务时为空 */
    private ScanStatus retireFinished() {
        if (active == null) return null;
        var status = active.status();
        if (status.endedAt() == null) return status;
        finished.put(status.runId(), status);
        if (finished.size() > retention) finished.pollFirstEntry();
        active = null;
        return null;
    }

    /** 前端轮询值。active 为空表示没有正在运行的任务，finished 只含当前进程保留的终态。
     * @param active 活跃任务快照 @param finished 最新完成者排在最前的不可变列表 */
    record Tasks(ScanStatus active, List<ScanStatus> finished) {}

    /** @return 同一时点的登记簿。只读一次 volatile 快照，使刚结束的任务进入正确分区。 */
    synchronized Tasks list() {
        var current = retireFinished();
        return new Tasks(current, List.copyOf(finished.reversed().values()));
    }

    /** @param id HTTP 路径中的标识 @return 已安全发布的快照 @throws NoSuchElementException 本实例无记录 */
    synchronized ScanStatus get(String id) {
        var current = retireFinished();
        if (current != null && current.runId().equals(id)) return current;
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
            admission.release();
        }
    }
}
