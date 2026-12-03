/* 文件许可回归。独立 JVM 实际尝试获得同一临时锁，验证操作系统看到的独占状态。 */
package researchradar;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 锁内的本 JVM 竞争应立即失败，其他进程只有在持有者退出后才可获得许可。 */
class ArxivAccessTest {
    @TempDir Path directory;

    /** 子 JVM 只尝试一次协议入口；特定退出码表示遇到另一个进程的占用。 */
    public static void main(String[] args) throws IOException {
        try { ArxivAccess.locked(Path.of(args[0]), () -> true); }
        catch (IOException busy) {
            if (!busy.getMessage().contains("另一进程")) throw busy;
            System.exit(23);
        }
    }

    /** @return 独立探针的实际退出码，子进程未及时完成即判失败。 */
    private int probe(Path lock) throws IOException {
        var child = new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),"-cp",
                System.getProperty("surefire.test.class.path"),getClass().getName(),lock.toString()).inheritIO().start();
        try {
            assertTrue(child.waitFor(10,TimeUnit.SECONDS));
            return child.exitValue();
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            throw new IOException(stop);
        } finally { child.destroyForcibly(); }
    }

    /** 三次接纳顺序均由同步调用确定，独立 JVM 的结果直接验证系统锁的存续和释放。 */
    @Test void localContenderPreservesOperatingSystemLock() throws IOException {
        var lock = directory.resolve("arxiv.lock");
        ArxivAccess.locked(lock, () -> {
            assertThrows(IOException.class, () -> ArxivAccess.locked(lock, () -> fail("同 JVM 重复接纳")));
            assertEquals(23,probe(lock));
            return true;
        });
        assertEquals(0,probe(lock));
    }

    /** 拒绝链接后须归还 JVM 许可，以便下一个合法扫描正常运行。 */
    @Test void symlinkRefusalReturnsPermit() throws IOException {
        var target = Files.writeString(directory.resolve("target"),"原文");
        var link = Files.createSymbolicLink(directory.resolve("lock"),target);
        assertThrows(IOException.class,() -> ArxivAccess.locked(link,() -> true));
        assertEquals("原文",Files.readString(target));
        assertEquals("成功",ArxivAccess.locked(directory.resolve("regular"),() -> "成功"));
    }
}
