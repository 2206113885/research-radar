/* HTTP 错误边界：按错误类别映射状态码，只输出固定的公开诊断。 */
package researchradar;

import java.io.IOException;
import java.sql.SQLException;
import java.util.NoSuchElementException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 所有控制器共用一种错误 DTO，驱动连接串、SQL、内部路径和堆栈均不进入响应。 */
@RestControllerAdvice
final class WebErrors {
    /** @param failure MVC 路由或业务读取抛出的异常 @return 对应的状态码与稳定错误结构 */
    @ExceptionHandler(Exception.class)
    ResponseEntity<WebDto.Error> handle(Exception failure) {
        if (failure instanceof WebCandidateQuery.InvalidParameter invalid)
            return error(400, "INVALID_PARAMETER", invalid.getMessage());
        if (failure instanceof NumberFormatException)
            return error(400, "INVALID_PARAMETER", "参数需要有效的非负十进制整数，每页容量为 1 至 100");
        if (failure instanceof java.nio.file.FileAlreadyExistsException)
            return error(409, "REPORT_CONFLICT", "简报路径已有冲突，保留现有内容");
        if (failure instanceof RunLedger.FileFailure)
            return error(500, "REPORT_FILE_FAILED", "简报文件写入或核验失败");
        if (failure instanceof HistoryRepository.UnconfirmedPublication)
            return error(503, "PUBLICATION_UNCONFIRMED", "简报文件已核验，数据库发布状态待确认");
        if (failure instanceof NoSuchElementException || failure instanceof RunLedger.MissingRun)
            return error(404, "NOT_FOUND", "未找到指定资源");
        if (failure instanceof SQLException sql) {
            // JDBC 用 SQLSTATE 表达类别。格式前提与网络故障可分别处理，其他 SQL 缺陷走 500。
            String state = sql.getSQLState();
            if ("P0050".equals(state)) return error(503,"KNOWLEDGE_SCHEMA_NOT_READY","我的科研需要显式升级至关系模型 11");
            if ("P0049".equals(state)) return error(503,"SCAN_SCHEMA_NOT_READY","统一扫描需要显式升级至关系模型 10");
            if ("P0048".equals(state)) return error(503,"RESEARCH_SCHEMA_NOT_READY","科研机会需要显式升级至关系模型 9");
            if ("P0047".equals(state)) return error(503,"EDA_SCHEMA_NOT_READY","数据分析需要显式升级至关系模型 8");
            if ("P0046".equals(state)) return error(503,"RELATION_SCHEMA_NOT_READY","科研资源关联需要显式升级至关系模型 7");
            if ("P0045".equals(state)) return error(503,"RESOURCE_SCHEMA_NOT_READY","科研资源需要显式升级至关系模型 6");
            if ("P0044".equals(state)) return error(503,"ANALYSIS_SCHEMA_NOT_READY","分析需要显式升级至关系模型 5");
            if ("P0043".equals(state)) return error(503, "FULLTEXT_SCHEMA_NOT_READY", "全文需要显式升级到关系模型 4");
            if ("P0042".equals(state))
                return error(503, "PAPER_SCHEMA_NOT_READY", "论文雷达需要关系模型 3，请在备份后显式升级");
            if ("55000".equals(state) || "42P01".equals(state) || "42703".equals(state) || "3F000".equals(state))
                return error(503, "SCHEMA_NOT_READY", "需要已显式初始化并导入历史的关系模型 2 至 11");
            if (state == null || state.startsWith("08") || state.startsWith("28") || state.startsWith("53")
                    || state.startsWith("57") || state.startsWith("58") || state.equals("3D000")
                    || state.equals("42501") || state.equals("55P03"))
                return error(503, "DATABASE_UNAVAILABLE", "数据库连接或读取服务不可用");
            return internal();
        }
        if (failure instanceof PlanHttp.Failure controlled) return error(409,"PLAN_ERROR",controlled.getMessage());
        if (failure instanceof IOException)
            return error(503, "HISTORY_UNAVAILABLE", "数据库存档无法通过读取校验");
        if (failure instanceof ErrorResponse mvc)
            return error(mvc.getStatusCode().value(), "HTTP_" + mvc.getStatusCode().value(), "请求无法处理");
        return internal();
    }

    /** @return 未预期错误，响应中只保留通用说明 */
    private static ResponseEntity<WebDto.Error> internal() {
        return error(500, "INTERNAL_ERROR", "服务内部错误");
    }

    /** @param status HTTP 状态码 @param code 机器代码 @param message 中文说明 @return 错误响应 */
    private static ResponseEntity<WebDto.Error> error(int status, String code, String message) {
        return ResponseEntity.status(status).contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(new WebDto.Error(code, message));
    }
}
