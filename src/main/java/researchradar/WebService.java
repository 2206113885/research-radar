/* 应用层：执行分页规则，并组织跨表核验后的来源、时期和冲突证据。 */
package researchradar;

import java.io.IOException;
import java.sql.SQLException;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.stream.Collectors;

/** 应用服务从构造器取得查询仓库。所有公开给 Web 的方法都只读取已提交事实。 */
final class WebService {
    /** 仓库拥有 JDBC 会话，服务不持有连接或跨请求的查询结果。 */
    private final WebRepository repository;

    /** @param repository 由容器注入的只读仓库 */
    WebService(WebRepository repository) { this.repository = repository; }

    /** @param raw 十进制非负整数字面量 @return 能作为 Java 页号或候选位置的数 */
    static int number(String raw) {
        if (!raw.matches("[0-9]+")) throw new NumberFormatException();
        return Integer.parseInt(raw);
    }

    /** @param raw 每页容量 @return 介于 1 和 100 的数量 */
    static int pageSize(String raw) {
        int size = number(raw);
        if (size < 1 || size > 100) throw new NumberFormatException();
        return size;
    }

    /** @return 已核对关系模型和导入标记的服务状态 */
    WebDto.Health health() throws SQLException, IOException { return repository.health(); }

    /** @param page 页号 @param size 容量 @param q 字面短语 @param channel 可选渠道
     * @param sort 排序名 @return 按组筛选、排序的候选摘要 */
    WebDto.Page<WebDto.Candidate> candidates(String page, String size, String q, String channel, String sort) throws SQLException, IOException {
        return repository.candidates(number(page), pageSize(size), WebCandidateQuery.parse(q, channel, sort));
    }

    /** @param rawId 来自摘要的组号 @return 该组的来源证据与多键冲突 */
    WebDto.Detail candidate(String rawId) throws SQLException, IOException {
        int id = number(rawId);
        var history = repository.history();
        if (id >= history.candidates().size()) throw new NoSuchElementException();
        var group = history.candidates().get(id);
        var locals = group.sources().stream().map(CandidateHistory.Evidence::local).collect(Collectors.toSet());
        var conflicts = history.claims().stream().filter(claim -> claim.identities().size() > 1)
                .filter(claim -> locals.contains(claim.local()) || claim.identities().contains(group.identity()))
                .map(WebService::object).toList();
        var sources = group.sources().stream().map(source -> new WebDto.Source(source.local().channel().name(),
                source.local().id(), source.snapshots().stream().map(WebService::object).toList(),
                source.periods().stream().map(p -> new WebDto.Period(p.firstSeen().toString(),
                        p.lastSeen().toString(), p.snapshots())).toList())).toList();
        return new WebDto.Detail(id, object(group.identity()), sources, conflicts);
    }

    /** @param value 严格校验后的历史值 @return 普通 JSON 对象，保留旧映射器的时间和身份表示 */
    private static Map<String, Object> object(Object value) {
        return HistoryDatabase.JSON.convertValue(value, WebRepository.OBJECT);
    }

    /** @param page 页号 @param size 容量 @param sort 固定排序名 @return 运行摘要 */
    WebDto.Page<WebDto.Run> runs(String page, String size, String sort) throws SQLException, IOException {
        boolean recent = switch (sort) {
            case "id-asc" -> false;
            case "startedAt-desc" -> true;
            default -> throw new WebCandidateQuery.InvalidParameter("不支持的运行排序");
        };
        return repository.runs(number(page), pageSize(size), recent);
    }

    /** @param id 原始 Run ID @return 指定事件 @throws NoSuchElementException 对应事件不存在 */
    WebDto.RunDetail run(String id) throws SQLException, IOException {
        return repository.run(id).orElseThrow();
    }
}
