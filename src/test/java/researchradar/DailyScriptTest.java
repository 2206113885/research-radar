/* 调度入口测试：复制脚本到带空格的临时项目，以替身启动器核对目录、参数、日志与退出码。 */
package researchradar;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.*;

/** 在两个目标系统运行真实 shell；测试的启动器只记录调用，避免下载或发出请求。 */
@EnabledOnOs({OS.MAC, OS.LINUX})
class DailyScriptTest {
    /** 每项独立创建工作目录、脚本副本、空 JAR 占位和 JDK 替身。 */
    @TempDir Path directory;

    /** @param backend 调用方式，default 表示无参数 @param code 成功或任意程序失败码；两种结果都须释放锁，且两个输出流内容可分别核查 */
    @ParameterizedTest @CsvSource({"default,0", "default,37", "--json,0", "--db,0", "--db,37"})
    void launchesFromOtherDirectoryAndPreservesStatus(String backend, int code) throws Exception {
        Path project = Files.createDirectory(directory.resolve("project with spaces")).toRealPath();
        Path script = Files.createDirectory(project.resolve("scripts")).resolve("run-daily.sh");
        Files.copy(Path.of("scripts/run-daily.sh"), script);
        Path jar = Files.createDirectories(project.resolve("target")).resolve("research-radar-0.4.10.2-all.jar");
        Files.createFile(jar);
        Path jdk = Files.createDirectory(directory.resolve("fake jdk"));
        Path java = Files.createDirectories(jdk.resolve("bin")).resolve("java");
        Files.writeString(java, """
                #!/bin/sh
                if [ "$1" = -version ]; then echo 'openjdk version "21.0.1"' >&2; exit 0; fi
                pwd
                printf '%s\\n' "$@"
                echo 诊断 >&2
                exit "$RADAR_TEST_EXIT"
                """);
        assertTrue(java.toFile().setExecutable(true));
        var builder = new ProcessBuilder("sh", script.toString()).directory(directory.toFile());
        if (!backend.equals("default")) builder.command().add(backend);
        builder.environment().remove("RADAR_WORK_DIR");
        builder.environment().put("JAVA_HOME", jdk.toString());
        builder.environment().put("RADAR_TEST_EXIT", String.valueOf(code));
        var process = builder.start();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        assertEquals(code, process.exitValue());
        Path logs = project.resolve("logs/daily");
        try (var folders = Files.list(logs)) {
            var runs = folders.toList();
            assertEquals(1, runs.size());
            assertEquals(List.of(project.toString(), "-Djava.net.useSystemProxies=true", "-jar", jar.toString(),
                    backend.equals("--db") ? "--scan-sources-db" : "--scan-sources"), Files.readAllLines(runs.getFirst().resolve("stdout.log")));
            assertEquals(List.of("诊断"), Files.readAllLines(runs.getFirst().resolve("stderr.log")));
        }
        // 模拟已经运行的另一份脚本，确保竞争者返回且不删除对方的锁。
        Path held = Files.createDirectory(logs.resolve("active"));
        var competing = builder.start();
        assertTrue(competing.waitFor(10, TimeUnit.SECONDS));
        assertNotEquals(0, competing.exitValue());
        assertTrue(Files.isDirectory(held));
    }
}
