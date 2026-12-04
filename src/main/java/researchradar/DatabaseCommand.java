/* 控制台适配器：把各个独立数据库命令连接到现有文件读取器、JDBC 仓库及历史报告。 */
package researchradar;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/** 连接只在显式数据库命令期间存活。单次 CLI 不需要连接池。 */
final class DatabaseCommand {
    /** 精确匹配各个保留命令，其余参数继续走原分派路径。 */
    static final Set<String> COMMANDS = Set.of("--db-check", "--db-init", "--db-import-history", "--db-list",
            "--db-upgrade", "--db-list-runs");
    /** 以下两个命令还需要一个位置参数 Run ID。 */
    static final Set<String> BY_ID = Set.of("--db-run", "--db-recover-report");

    /** 工具入口没有实例状态。 */
    private DatabaseCommand() {}

    /** @param env 进程环境；测试可替换为独立库的配置
     * @return 由调用者关闭的本机连接
     * @throws SQLException 数据库不存在、拒绝认证或服务不可达 */
    static Connection connect(Map<String, String> env) throws SQLException {
        String database = env.getOrDefault("RADAR_DB_NAME", "");
        String user = env.getOrDefault("RADAR_DB_USER", "");
        if (!database.matches("[a-zA-Z0-9_]+") || user.isBlank())
            throw new IllegalArgumentException("请设置 RADAR_DB_NAME（字母、数字、下划线）及 RADAR_DB_USER");
        String port = env.getOrDefault("RADAR_DB_PORT", "5432");
        if (!port.matches("[0-9]{1,5}") || Integer.parseInt(port) < 1 || Integer.parseInt(port) > 65535)
            throw new IllegalArgumentException("RADAR_DB_PORT 超出有效端口范围");
        var properties = new Properties();
        properties.setProperty("user", user);
        if (env.containsKey("RADAR_DB_PASSWORD")) properties.setProperty("password", env.get("RADAR_DB_PASSWORD"));
        properties.setProperty("connectTimeout", "5");
        // 驱动读等待略长于服务端单语句预算，让锁和语句诊断优先返回。
        properties.setProperty("socketTimeout", "45");
        return DriverManager.getConnection("jdbc:postgresql://127.0.0.1:" + port + "/" + database, properties);
    }

    /** @param command 已精确匹配的操作
     * @param file 启动目录下的 v2 历史，只有导入才读取
     * @param env 连接配置
     * @param out 成功报告
     * @param err 失败原因
     * @return 成功时 0，输入、连接或迁移失败时 1 */
    static int run(String command, Path file, Map<String, String> env, PrintStream out, PrintStream err) {
        return run(command, null, file, env, out, err);
    }

    /** 根据命令分别进行版本升级、运行核对、简报恢复或原有迁移操作。
     * @param id 查询或恢复已有事件所需的原始标识，其余命令传 null */
    static int run(String command, String id, Path file, Map<String, String> env, PrintStream out, PrintStream err) {
        try {
            if (command.equals("--db-list")) {
                CandidateHistoryReport.list(new PostgresHistoryStore(env).load(), out);
                return 0;
            }
            // 先完整解析并检查源文件，再获取 JDBC 连接。缺失文件不能被当成有效空档。
            var input = command.equals("--db-import-history") ? new CandidateHistoryStore(file).load(false) : null;
            try (var connection = connect(env)) {
                if (command.equals("--db-check")) {
                    var meta = connection.getMetaData();
                    out.printf("已连接 PostgreSQL %s，JDBC %s%n", meta.getDatabaseProductVersion(), meta.getDriverVersion());
                    return 0;
                }
                var store = new HistoryDatabase(connection, env.getOrDefault("RADAR_DB_SCHEMA", "research_radar"));
                switch (command) {
                    case "--db-init" -> out.println(store.initialize() ? "项目 schema 已初始化" : "项目 schema 已初始化过");
                    case "--db-upgrade" -> out.println(store.upgrade() ? "关系模型已升级至 10" : "当前已是关系模型 10");
                    case "--db-list-runs" -> store.runs().list(out);
                    case "--db-run" -> {
                        var entry = store.runs().get(id);
                        out.println("运行 " + id + " 已提交 | " + RunLedger.status(entry.published()));
                        out.println(entry.event().toPrettyString());
                    }
                    case "--db-recover-report" -> out.println("科研简报已核验：" +
                            store.runs().recover(id, file.toAbsolutePath().getParent().resolve("reports")));
                    case "--db-import-history" -> {
                        out.println(store.importHistory(input) ? "导入已提交，逐字段核对一致" : "已导入相同历史，逐字段核对一致");
                        MigrationAudit.print(input, out);
                    }
                    default -> throw new IllegalArgumentException("未知数据库命令");
                }
                return 0;
            }
        } catch (SQLException | IOException | RuntimeException failure) {
            err.println("数据库操作失败：" + failure.getMessage());
            return 1;
        }
    }
}
