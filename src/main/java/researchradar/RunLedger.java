/* 运行事件模块：连接历史事务内的发现明细与提交后的简报发布、查询和恢复。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Arrays;
import static java.nio.charset.StandardCharsets.UTF_8;
import static researchradar.HistoryDatabase.JSON;

/** 借用调用者的会话。insert 必须使用历史事务，recover 使用独立的自动提交连接。
 * @param connection 已绑定项目 schema 的 JDBC 会话 */
record RunLedger(Connection connection) {
    /** 数据库的一次不可变发现及其单独更新的发布标记。
     * @param event 可查询的扫描证据、计数及变化成员
     * @param markdown 事务中一次渲染的完整原文
     * @param published 最近一次成功文件核验是否已登记 */
    record Entry(JsonNode event, String markdown, boolean published) {}

    /** 缺失事件与文件系统错误分别映射成 HTTP 404 和发布故障。 */
    static final class MissingRun extends IOException {
        /** Java 异常序列化版本。 */
        private static final long serialVersionUID = 1L;
        /** @param id CLI 核对的原始运行标识 */
        MissingRun(String id) { super("当前未查到已提交运行 " + id + "，无法确认该次提交"); }
    }

    /** 文件系统阶段失败，数据库事件已读出，尚未尝试发布登记。 */
    static final class FileFailure extends IOException {
        /** Java 异常序列化版本。 */
        private static final long serialVersionUID = 1L;
        /** @param cause 原始文件诊断，供 CLI 使用 */
        FileFailure(IOException cause) { super(cause.getMessage(), cause); }
    }

    /** 只收录发生变化的组。重复与未命中确认只计数，避免把整个候选历史复制到每次运行。
     * @param run 唯一标识、实际启动时间、词表及分页证据
     * @param window 此次请求使用的固定窗口
     * @param observed 状态锁内生成的实际观察时刻
     * @param comparison 本事务的历史比较
     * @throws SQLException 重复标识或数据库约束失败
     * @throws IOException 序列化或逐字段回读失败 */
    void insert(ScanRun run, ScanWindow window, Instant observed, HistoryComparison comparison)
            throws SQLException, IOException {
        var event = JSON.createObjectNode();
        event.put("startedAt", run.started.toString()).put("observedAt", observed.toString())
                .put("windowStart", window.start().toString()).put("windowEnd", window.end().toString());
        event.set("keywords", JSON.valueToTree(run.keywords));
        event.set("sources", JSON.valueToTree(run.sources));
        event.set("counts", JSON.valueToTree(comparison.counts()));
        event.set("changes", JSON.valueToTree(comparison.changes().stream()
                .filter(change -> !change.unchanged()).toList()));
        var expected = new Entry(event, ResearchBrief.render(run, window, comparison), false);
        // 主键冲突一律失败，连同已经执行的历史增量一起回滚。
        try (var statement = connection.prepareStatement(
                "INSERT INTO scan_run(run_id,event,markdown) VALUES (?,?::jsonb,?)")) {
            statement.setString(1, run.id);
            statement.setString(2, event.toString());
            statement.setString(3, expected.markdown());
            statement.executeUpdate();
        }
        if (!expected.equals(get(run.id))) throw new IOException("运行事件或简报原文回读不一致");
    }

    /** 独立查询只看见已提交事件；历史事务本身也用相同方法核验自己的写入。
     * @param id 控制台给出的原始 Run ID，作为 JDBC 参数传入
     * @return 不依赖当前历史的本次结果
     * @throws SQLException 查询失败
     * @throws IOException 未找到该事件或无法解析 */
    Entry get(String id) throws SQLException, IOException {
        try (var statement = connection.prepareStatement("SELECT event,markdown,published FROM scan_run WHERE run_id=?")) {
            statement.setString(1, id);
            try (var rows = statement.executeQuery()) {
                if (!rows.next()) throw new MissingRun(id);
                return new Entry(JSON.readTree(rows.getString(1)), rows.getString(2), rows.getBoolean(3));
            }
        }
    }

    /** @param out 逐行列出可核对的标识及数据库所记发布状态；列表无需装载简报正文。
     * @throws SQLException 查询失败 */
    void list(PrintStream out) throws SQLException {
        try (var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT run_id,published FROM scan_run ORDER BY run_id")) {
            out.println("已提交运行 | 简报发布状态");
            while (rows.next()) out.println(rows.getString(1) + " | " + status(rows.getBoolean(2)));
        }
    }

    /** @param published 数据库中的确认标记 @return 人可读的发布状态 */
    static String status(boolean published) { return published ? "已确认发布" : "待确认发布"; }

    /** 核验文件后再登记发布。即使上次已经登记，也重新核验当前目录中的实际字节。
     * @param id 要恢复的既有运行
     * @param reports 本地简报目录
     * @return 已核验的本地路径
     * @throws SQLException 数据库读取或发布状态更新失败
     * @throws IOException 同名文件冲突、系统无法发布或未找到事件 */
    Path recover(String id, Path reports) throws SQLException, IOException {
        var entry = get(id);
        // 同时防御非法数据库内容。文件名只能由单一标识及固定后缀构成。
        if (!id.matches("[A-Za-z0-9.+-]+")) throw new IOException("运行标识不可作为文件名");
        var target = reports.resolve(id + ".md");
        byte[] expected = entry.markdown().getBytes(UTF_8);
        try {
            verifyFile(reports, target, expected);
        } catch (FileAlreadyExistsException conflict) {
            throw conflict;
        } catch (IOException failure) {
            throw new FileFailure(failure);
        }
        if (!entry.published()) {
            try (var mark = connection.prepareStatement("UPDATE scan_run SET published=true WHERE run_id=? RETURNING published")) {
                mark.setString(1, id);
                try (var rows = mark.executeQuery()) {
                    if (!rows.next() || !rows.getBoolean(1)) throw new SQLException("发布确认未保存");
                }
            } catch (SQLException failure) {
                throw new HistoryRepository.UnconfirmedPublication(failure);
            }
        }
        return target;
    }

    /** @param reports 启动时选定的简报目录 @param target 已限制为单一文件名的目标
     * @param expected 数据库原文的 UTF-8 字节 @throws IOException 名称冲突或文件系统发布失败 */
    private static void verifyFile(Path reports, Path target, byte[] expected) throws IOException {
        // data 与 reports 都属于本机发布目录，已有链接不能将发布改道到其他位置。
        if (Files.isSymbolicLink(reports) || (reports.getParent() != null && Files.isSymbolicLink(reports.getParent())))
            throw new FileAlreadyExistsException("简报文件冲突，目录为符号链接：" + reports);
        Files.createDirectories(reports);
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            var temp = Files.createTempFile(reports, ".brief-", ".tmp");
            try {
                Files.write(temp, expected);
                // 同目录硬链接一次公布完整文件，目标已经存在时操作系统拒绝覆盖。
                try {
                    Files.createLink(target, temp);
                } catch (FileAlreadyExistsException concurrent) {
                    // 另一个发布者抢先创建。下方统一按内容判断是否确属同一份简报。
                } catch (UnsupportedOperationException unsupported) {
                    throw new IOException("文件系统不支持硬链接发布，请在支持的目录恢复", unsupported);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        }
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
            throw new FileAlreadyExistsException("简报文件冲突，保留现有内容：" + target);
        // 打开文件本身也禁止跟随链接，核验的是此次发布的实际字节。
        try (var input = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
            if (!Arrays.equals(expected, input.readNBytes(expected.length)) || input.read() != -1)
                throw new FileAlreadyExistsException("简报文件冲突，保留现有内容：" + target);
        }
    }
}
