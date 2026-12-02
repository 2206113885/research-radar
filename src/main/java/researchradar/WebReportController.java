/* 运行简报的 HTTP 适配层：从已提交事件取原文，或在固定目录恢复一份副本。 */
package researchradar;

import java.io.IOException;
import java.sql.SQLException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 两个方法使用不同的存储能力。读者仅需只读库，恢复者还需要本机目录和发布登记权限。
 * @param repository 只读查询仓库 @param store 持有恢复能力的数据库后端 */
@RestController
@RequestMapping("/api/v1/runs/{id}")
record WebReportController(WebRepository repository, PostgresHistoryStore store) {
    /** @param runId 已核验的事件 @param published 数据库确认的发布结果 */
    record Recovered(String runId, boolean published) {}

    /** @param id 运行主键 @return 数据库原文，以 UTF-8 纯文本展示，包括未发布事件 */
    @GetMapping(value = "/report", produces = "text/plain;charset=UTF-8")
    ResponseEntity<String> report(@PathVariable("id") String id) throws SQLException, IOException {
        return ResponseEntity.ok().header("X-Content-Type-Options", "nosniff")
                .body(repository.report(id).orElseThrow());
    }

    /** @param id 运行主键 @return 只有文件字节和数据库登记均核验成功时才返回成功 */
    @PostMapping(value = "/recover-report", produces = "application/json")
    Recovered recover(@PathVariable("id") String id) throws SQLException, IOException {
        store.recover(id, WebApplication.DATA.resolve("reports"));
        return new Recovered(id, true);
    }
}
