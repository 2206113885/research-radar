/*
 * 构建迁移回归入口：把 V0.0.5 的八组独立检查接到 JUnit Platform，保留每组内部的所有断言。
 */
package researchradar;

import java.io.IOException;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import researchradar.filter.DatasetFilterTest;
import researchradar.model.DatasetCatalogTest;
import researchradar.model.DatasetTest;
import researchradar.store.DatasetStoreLinkTest;
import researchradar.store.DatasetStoreLockTest;
import researchradar.store.DatasetStoreTest;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** 每个测试方法调用一个旧入口。AssertionError 或意外异常会直接传给 Jupiter 并写入 Surefire 报告。 */
class LegacyRegressionTest {
    /** 六字段构造、原文保留、缺失参数及各字段读回值。 */
    @Test
    void dataset() {
        DatasetTest.main(new String[0]);
    }

    /** 按来源与 ID 判重、首次加入顺序、只读快照和空引用。 */
    @Test
    void catalog() {
        DatasetCatalogTest.main(new String[0]);
    }

    /** 标题与描述匹配、原始顺序及土耳其语环境下的大小写转换。 */
    @Test
    void filter() {
        // 有些运行环境的显示语言和格式语言不同。检查旧入口退出后仍能读到原来的进程设置。
        Locale display = Locale.getDefault(Locale.Category.DISPLAY);
        Locale format = Locale.getDefault(Locale.Category.FORMAT);
        DatasetFilterTest.main(new String[0]);
        assertEquals(display, Locale.getDefault(Locale.Category.DISPLAY));
        assertEquals(format, Locale.getDefault(Locale.Category.FORMAT));
    }

    /** 实际入口输出的模拟声明、详情、计数、筛选及用法提示。 */
    @Test
    void console() {
        MainTest.main(new String[0]);
    }

    /** 临时目录内的六字段往返、写入失败和真实 CLI 子进程。
     * @throws Exception 测试文件或子进程操作失败 */
    @Test
    void store() throws Exception {
        DatasetStoreTest.main(new String[0]);
    }

    /** 三个写入者争锁、独立 JVM 观察到的冲突和失败后重试。
     * @throws Exception 测试文件、线程协调或子进程操作失败 */
    @Test
    void storeLock() throws Exception {
        DatasetStoreLockTest.main(new String[0]);
    }

    /** 保存有效与悬空符号链接时，核对链接本身和目标字节。
     * @throws IOException 测试文件操作失败 */
    @Test
    void storeLink() throws IOException {
        DatasetStoreLinkTest.main(new String[0]);
    }

    /** 本地 HTTP 请求、状态检查、网络故障、两类超时与线程中断。
     * @throws Exception 测试服务器或线程操作失败 */
    @Test
    void zenodoClient() throws Exception {
        ZenodoClientTest.main(new String[0]);
    }
}
