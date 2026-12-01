/*
 * 本地路径回归测试：让 DatasetStore 面对有效和悬空的历史文件符号链接，
 * 直接核对目录项指向与目标字节。所有文件都在测试自己的临时目录内。
 */
package researchradar.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import static researchradar.store.DatasetStoreTest.check;

/** 验证保存对历史路径本身的约束，并保留已有的悬空链接读取错误。 */
public final class DatasetStoreLinkTest {
    /** 只有静态测试入口。 */
    private DatasetStoreLinkTest() {}

    /**
     * 先用有效空目录作为链接目标，再移除临时目标来测试悬空链接。
     * @param args 无需参数
     * @throws IOException 环境无法创建链接，或其他真实文件操作失败
     */
    public static void main(String[] args) throws IOException {
        Path root = Files.createTempDirectory("radar-link-");
        try {
            Path target = root.resolve("target.properties");
            Path link = root.resolve("history.properties");
            Files.writeString(target, "# 测试目标\ncount=0\n");
            byte[] original = Files.readAllBytes(target);
            try {
                Files.createSymbolicLink(link, target.getFileName());
            } catch (UnsupportedOperationException | IOException unavailable) {
                throw new IOException("此环境未能建立测试符号链接，链接行为未经验证", unavailable);
            }

            DatasetStore store = new DatasetStore(link);
            expectSaveRejected(store);
            // readSymbolicLink 直接读取链接记录的相对路径；如果已被替换成普通文件，该操作会失败。
            check(Files.readSymbolicLink(link).equals(target.getFileName()), "有效链接指向发生变化");
            check(Arrays.equals(original, Files.readAllBytes(target)), "有效链接的目标字节发生变化");

            Files.delete(target);
            try {
                store.load();
                throw new AssertionError("悬空链接被读成空历史");
            } catch (IOException missing) {
                check(missing.getMessage().contains("符号链接"), "应诊断悬空链接：" + missing);
            }
            expectSaveRejected(store);
            check(Files.readSymbolicLink(link).equals(target.getFileName())
                    && Files.notExists(target, LinkOption.NOFOLLOW_LINKS), "悬空链接或缺失目标发生变化");
        } finally {
            DatasetStoreTest.deleteTestDirectory(root);
        }
        System.out.println("DatasetStoreLinkTest 通过（拒绝保存有效和悬空链接，保留链接指向与目标字节）");
    }

    /**
     * 即使本批为空也可能触发整文件替换，因此直接检查保存操作是否明确拒绝链接。
     * @param store 指向临时符号链接的存储对象
     */
    private static void expectSaveRejected(DatasetStore store) {
        try {
            store.mergeAndSave(List.of());
            throw new AssertionError("保存未拒绝符号链接");
        } catch (IOException rejected) {
            check(rejected.getMessage().contains("符号链接"), "应指出历史文件为符号链接：" + rejected);
        }
    }
}
