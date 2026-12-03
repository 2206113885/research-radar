/* 本机会员连接保险库。私有目录独立于科研数据库及工作目录，文件替换与刷新共用跨进程锁。 */
package researchradar;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.Set;

/** 只有持有锁的回调才能读改写同一份注册。首次明确登录才创建安装标识。 */
final class PlanVault {
    /** 各实例在打开通道前先取得 JVM 许可，避免同进程通道关闭干扰另一线程的系统锁。 */
    private static final java.util.concurrent.locks.ReentrantLock LOCAL = new java.util.concurrent.locks.ReentrantLock();
    private final Path directory;
    private static final Set<PosixFilePermission> DIRECTORY = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> FILE = PosixFilePermissions.fromString("rw-------");
    PlanVault(Path directory) { this.directory = directory; }
    @FunctionalInterface interface Operation<T> { T apply(ObjectNode state) throws IOException; }
    /** 在 JVM 内先串行，再取得固定文件锁，旋转令牌后原子发布完整状态。 */
    <T> T access(boolean create, Operation<T> action) throws IOException {
        try {
            if (!LOCAL.tryLock(4,java.util.concurrent.TimeUnit.SECONDS)) throw new PlanHttp.Failure("会员连接正忙");
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt(); throw new PlanHttp.Failure("会员连接已中断");
        }
        try { return locked(create,action); }
        finally { LOCAL.unlock(); }
    }
    /** 系统文件锁竞争时立即返回，后台推理不无限等待另一个进程刷新。 */
    private <T> T locked(boolean create, Operation<T> action) throws IOException {
        if (!Files.exists(directory,LinkOption.NOFOLLOW_LINKS)) {
            if (!create) return action.apply(PlanHttp.JSON.createObjectNode());
            try { Files.createDirectory(directory,PosixFilePermissions.asFileAttribute(DIRECTORY)); }
            catch (FileAlreadyExistsException concurrent) { /* 继续核对目录权限。 */ }
        }
        if (!Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS) || !Files.getPosixFilePermissions(directory).equals(DIRECTORY))
            throw new PlanHttp.Failure("凭据目录权限异常");
        var file = directory.resolve("connection.json");
        try (var channel = FileChannel.open(directory.resolve("connection.lock"),
                Set.of(StandardOpenOption.CREATE,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),PosixFilePermissions.asFileAttribute(FILE));
             var lock = channel.tryLock()) {
            if (lock==null || !lock.isValid()) throw new PlanHttp.Failure("会员连接正忙");
            var state = PlanHttp.JSON.createObjectNode();
            if (Files.exists(file,LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || !Files.getPosixFilePermissions(file).equals(FILE))
                    throw new PlanHttp.Failure("凭据文件权限异常");
                state = PlanHttp.JSON.readValue(Files.readAllBytes(file),ObjectNode.class);
            }
            var before = state.deepCopy();
            T result = action.apply(state);
            if (!before.equals(state)) {
                var tmp = Files.createTempFile(directory,"update-",".tmp",PosixFilePermissions.asFileAttribute(FILE));
                try {
                    Files.write(tmp,PlanHttp.JSON.writeValueAsBytes(state));
                    Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                } finally { Files.deleteIfExists(tmp); }
            }
            return result;
        }
    }
}
