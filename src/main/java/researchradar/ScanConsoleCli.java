/* CLI 统一扫描入口。使用与工作台相同的计划、窗口验证与账本。 */
package researchradar;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 只分派显式请求。--preview 只展示配置，--execute 主动发起采集。 */
final class ScanConsoleCli {
    /** CLI 参数白名单。平台地址、凭据和数据库由固定配置提供。 */
    private static final Set<String> OPTIONS = Set.of("--sources", "--days", "--start", "--end", "--zone");

    /** 静态入口由 Main 调用。 */
    private ScanConsoleCli() {}

    /** @return 为完整或有限覆盖返回 0，失败、部分失败和不确定返回 1 */
    static int run(String[] args, SourcesScanCommand datasets, Map<String, String> env, Path directory, Clock clock) {
        if (args.length < 2 || !Set.of("--preview", "--execute").contains(args[1])) {
            System.err.println("用法：--scan-console (--preview|--execute) --sources ZENODO,DATACITE,ARXIV,GITHUB,HUGGINGFACE "
                    + "[--days 1|7|30 或 --start <ISO UTC> --end <ISO UTC> 或 --start <日期> --end <日期> --zone <时区>]");
            return 1;
        }
        var options = new HashMap<String, String>();
        for (int i = 2; i < args.length; i += 2) {
            if (i + 1 == args.length || !OPTIONS.contains(args[i]) || args[i + 1].isBlank() || args[i + 1].length() > 120
                    || options.putIfAbsent(args[i], args[i + 1]) != null) {
                System.err.println("无效或重复的扫描参数");
                return 1;
            }
        }
        var scanners = new EnumMap<ResourceSource, ResourceScanner>(ResourceSource.class);
        Arrays.stream(ResourceSource.values()).forEach(s -> scanners.put(s, new ResourceScanner(s)));
        var console = new ScanConsole(env, datasets, new PostgresHistoryStore(env), new ArxivScan(),
                new PaperStore(env), scanners, new ResourceStore(env), directory, clock);
        try {
            var plan = console.plan(options.getOrDefault("--sources", ""), options.getOrDefault("--days", ""),
                    options.getOrDefault("--start", ""), options.getOrDefault("--end", ""), options.getOrDefault("--zone", ""));
            var output = HistoryDatabase.JSON.writerWithDefaultPrettyPrinter();
            if (args[1].equals("--preview")) {
                System.out.println(output.writeValueAsString(plan));
                return 0;
            }
            var accepted = console.prepare(UUID.randomUUID(), plan, "CLI_MANUAL");
            System.err.println("统一扫描任务 " + accepted.id());
            try (var connection = console.accept(accepted)) {
                var result = console.execute(accepted, connection);
                System.out.println(output.writeValueAsString(result));
                return result.state() == ScanConsole.State.COMPLETE || result.state() == ScanConsole.State.LIMITED ? 0 : 1;
            }
        } catch (ScanConsoleStore.Busy busy) {
            System.err.println("该 schema 已有活跃统一扫描");
        } catch (SQLException failure) {
            System.err.println("统一扫描数据库操作失败（" + failure.getSQLState() + "），请核对模型 10、导入标记及现有运行记录");
        } catch (IOException | IllegalArgumentException invalid) {
            System.err.println("统一扫描失败：" + invalid.getMessage());
        }
        return 1;
    }
}
