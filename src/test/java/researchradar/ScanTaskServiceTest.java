/* 任务生命周期回归：用门闩决定工作线程所在的步骤，独立检查中断和终态淘汰。 */
package researchradar;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.NoSuchElementException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 不依赖网络或数据库。每个用例为自己创建并销毁唯一工作线程。 */
class ScanTaskServiceTest {
    /** 所有运行记录留在 JUnit 管理的独立目录。 */
    @TempDir Path directory;

    /** 等待真实的终态发布，超时作为测试失败，避免猜测线程执行速度。
     * @param service 待查服务 @param id 本例已接纳的任务 @return 带结束时间的快照 */
    private static ScanStatus terminal(ScanTaskService service, String id) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            var status = service.get(id);
            if (status.endedAt() != null) return status;
            Thread.sleep(5);
        }
        throw new AssertionError("任务未进入终态");
    }

    /** 开启写入时，宽泛监听或信任代理头都应在构造 Bean 时失败。 */
    @Test void requiresDirectLoopbackBinding() {
        try (var service = new ScanTaskService(directory, Clock.systemUTC(), 1, ScanRun::unexpected)) {
            assertThrows(IllegalArgumentException.class, () -> new WebScanController(service, true, "0.0.0.0", "none"));
            assertThrows(IllegalArgumentException.class, () -> new WebScanController(service, true, "127.0.0.1", "framework"));
        }
    }

    /** 失败也释放资格。第三项完成后，容量二的登记簿淘汰第一项。 */
    @Test void retainsNewestTerminalRecordsAcrossFailures() throws Exception {
        try (var service = new ScanTaskService(directory, Clock.systemUTC(), 2, run -> {
            run.step(ScanStatus.Stage.CONFIGURATION);
            throw new IllegalStateException("内部异常样本");
        })) {
            var first = service.submit();
            assertEquals(ScanStatus.State.ACCEPTED, first.state());
            var failed = terminal(service, first.runId());
            assertEquals(ScanStatus.State.FAILED, failed.state());
            assertEquals(ScanStatus.Stage.CONFIGURATION, failed.stage());
            String second = service.submit().runId();
            terminal(service, second);
            String third = service.submit().runId();
            terminal(service, third);
            assertThrows(NoSuchElementException.class, () -> service.get(first.runId()));
            assertNotNull(service.get(second));
        }
    }

    /** 在明确进入存储阶段后关闭服务。工作线程接收中断并模拟存储层返回确认丢失。 */
    @Test void shutdownPreservesUncertainCommit() throws Exception {
        var saving = new CountDownLatch(1);
        var blocked = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        var service = new ScanTaskService(directory, Clock.systemUTC(), 1, run -> {
            run.step(ScanStatus.Stage.STORAGE);
            saving.countDown();
            try {
                blocked.await();
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
                interrupted.countDown();
                run.storageFailed(new HistoryRepository.UnconfirmedCommit("模拟连接断开", new IOException()));
                run.finish(null, 1, System.out, System.err);
            }
        });
        try {
            String id = service.submit().runId();
            assertTrue(saving.await(3, TimeUnit.SECONDS));
            assertFalse(assertThrows(ScanTaskService.Unavailable.class, service::submit).closing);
            service.close();
            assertEquals(0, interrupted.getCount());
            assertTrue(assertThrows(ScanTaskService.Unavailable.class, service::submit).closing);
            var status = terminal(service, id);
            assertEquals(ScanStatus.State.COMMIT_UNKNOWN, status.state());
            assertEquals("提交结果不确定", status.historyStatus());
            assertNull(status.counts());
        } finally {
            blocked.countDown();
            service.close();
        }
    }
}
