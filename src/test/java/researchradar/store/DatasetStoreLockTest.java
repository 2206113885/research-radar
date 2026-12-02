/*
 * 存储并发回归测试：在临时目录让两个 DatasetStore 实例与真实 Main 子进程争用同一历史。
 * 复用 DatasetStoreTest 的命令行和清理方法，直接观察文件锁对另一 JVM 的效果。
 */
package researchradar.store;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.AbstractList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import researchradar.model.Dataset;
import static researchradar.store.DatasetStoreTest.check;

/** 从竞争者能否写入以及磁盘最终内容，验证一次保存从读取到替换都受保护。 */
public final class DatasetStoreLockTest {
    /** 测试只有静态入口，无需创建对象。 */
    private DatasetStoreLockTest() {}

    /**
     * 在隔离的工作目录测试 A、B、C 的交错执行，再验证保存异常后的重试。
     * @param args 无需参数
     * @throws Exception 文件操作、启动子进程或有时间上限的等待失败
     */
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("radar-lock-");
        try {
            testThreeWriters(root);
            testRetryAfterFailure(root.resolve("retry.properties"));
        } finally {
            DatasetStoreTest.deleteTestDirectory(root);
        }
        System.out.println("DatasetStoreLockTest 通过（B 被拒绝，C 先退出 1、重试退出 0，最终四条，异常后可重试）");
    }

    /**
     * A 在合并第一条记录前停住；先等待 B 完整退出，再启动 C 检查操作系统层的锁。
     * @param root 子进程的临时工作目录
     * @throws Exception 任务失败、同步超时或临时文件无法读写
     */
    private static void testThreeWriters(Path root) throws Exception {
        Path file = root.resolve("data/datasets.properties");
        Dataset a = new Dataset("A", "并发测试", "写入者 A 的记录", "模拟来源",
                LocalDate.of(2026, 12, 2), URI.create("urn:example:a"));
        CountDownLatch historyLoaded = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        // 用受控列表观察生产代码开始遍历输入的时刻。此时 A 已取得两层保护并读完历史。
        // 第一个闩锁通知测试线程，第二个闩锁由测试线程放行 A；无需猜测线程调度速度。
        List<Dataset> discoveries = new AbstractList<>() {
            /**
             * 遍历唯一元素时暂停 A，直到测试线程验证完两位竞争者。
             * @param index 元素下标，只接受 0
             * @return 写入者 A 独有的模拟记录
             * @throws IndexOutOfBoundsException 请求的下标越界
             * @throws AssertionError 等待放行超时或中断
             */
            @Override
            public Dataset get(int index) {
                if (index != 0) {
                    throw new IndexOutOfBoundsException(index);
                }
                historyLoaded.countDown();
                try {
                    check(resume.await(30, TimeUnit.SECONDS), "A 等待放行超时");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("A 的等待被中断", interrupted);
                }
                return a;
            }

            /**
             * 数量查询直接返回，以读取元素的时刻作为同步点。
             * @return 固定的记录数 1
             */
            @Override
            public int size() {
                return 1;
            }
        };

        // 两个工作线程分别执行 A 和 B；测试主线程只负责发出信号、等待和检查。
        try (var workers = Executors.newFixedThreadPool(2)) {
            Future<DatasetStore.SaveResult> first = workers.submit(() -> new DatasetStore(file).mergeAndSave(discoveries));
            try {
                check(historyLoaded.await(10, TimeUnit.SECONDS), "A 未进入合并阶段");
                // B 使用同一 JVM 内的另一个实例。等待其异常处理结束，旧实现此时已关闭 B 的通道。
                var second = workers.submit(() -> {
                    try {
                        new DatasetStore(file).mergeAndSave(List.of());
                        throw new AssertionError("B 在 A 保存期间成功写入");
                    } catch (IOException busy) {
                        check(busy.getMessage().contains("正在保存"), "B 应报告保存冲突：" + busy);
                    }
                });
                second.get(10, TimeUnit.SECONDS);
                String busy = DatasetStoreTest.cli(root, 1, "--save-demo");
                check(busy.contains("正在保存") && Files.notExists(file), "C 应报告冲突，历史仍未发布");

                resume.countDown();
                check(first.get(10, TimeUnit.SECONDS).equals(new DatasetStore.SaveResult(List.of(a), 0, 1)),
                        "A 应成功加入一条");
            } finally {
                // 若断言或子进程失败，取消仍在等待的 A，避免它继续写入。正常完成的 Future 不受影响。
                first.cancel(true);
            }
        }

        String saved = DatasetStoreTest.cli(root, 0, "--save-demo");
        check(saved.contains("新增数量：3") && saved.contains("保存后的总数：4"), "C 重试后应加入三条");
        List<String> ids = new DatasetStore(file).load().getDatasets().stream().map(Dataset::getId).toList();
        check(ids.equals(List.of("A", "DEMO-001", "DEMO-002", "DEMO-003")), "磁盘成员或顺序错误：" + ids);
    }

    /**
     * 让已获得许可的写入者遇到格式错误，修复临时输入后在原 JVM 中立即保存。
     * @param file 临时历史路径
     * @throws IOException 正常保存或测试文件读写失败
     */
    private static void testRetryAfterFailure(Path file) throws IOException {
        Files.writeString(file, "count=坏值\n");
        DatasetStore store = new DatasetStore(file);
        try {
            store.mergeAndSave(List.of());
            throw new AssertionError("损坏历史应中止保存");
        } catch (IOException invalid) {
            check(invalid.getMessage().contains("历史文件格式错误"), "应报告解析错误：" + invalid);
        }
        Files.writeString(file, "count=0\n");
        check(store.mergeAndSave(List.of()).total() == 0, "异常后的保存应能重新取得许可");
    }
}
