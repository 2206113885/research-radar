/* MVC 适配器：将五个查询路由映射到应用服务，Jackson 3 将返回值写为 JSON。 */
package researchradar;

import java.io.IOException;
import java.sql.SQLException;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** HTTP 层只解析路由和查询参数；分页规则与证据选择交给服务。 */
@RestController
@RequestMapping(value = "/api/v1", produces = "application/json")
final class WebController {
    /** 容器注入的查询服务，所有路由共用。 */
    private final WebService service;

    /** @param service 负责应用规则的服务 */
    WebController(WebService service) { this.service = service; }

    /** @return HTTP 200 表示数据库满足读取前提；依赖失败由统一处理器返回 503 */
    @GetMapping("/health")
    WebDto.Health health() throws SQLException, IOException { return service.health(); }

    /** @param parameters HTTP 查询串 @return 候选组摘要页 */
    @GetMapping("/candidates")
    WebDto.Page<WebDto.Candidate> candidates(@RequestParam MultiValueMap<String, String> parameters)
            throws SQLException, IOException {
        return service.candidates(parameter(parameters, "page", "0"), parameter(parameters, "size", "20"),
                parameter(parameters, "q", ""), parameter(parameters, "channel", null),
                parameter(parameters, "sort", "id-asc"));
    }

    /** @param id 摘要中的整数序号 @return 含来源证据的详情 */
    @GetMapping("/candidates/{id}")
    WebDto.Detail candidate(@PathVariable("id") String id) throws SQLException, IOException {
        return service.candidate(id);
    }

    /** @param parameters HTTP 查询串 @return 已提交运行的分页列表 */
    @GetMapping("/runs")
    WebDto.Page<WebDto.Run> runs(@RequestParam MultiValueMap<String, String> parameters)
            throws SQLException, IOException {
        return service.runs(parameter(parameters, "page", "0"), parameter(parameters, "size", "20"),
                parameter(parameters, "sort", "id-asc"));
    }

    /** @param id 数据库中原样保存的 Run ID @return 已提交的原始事件和发布确认 */
    @GetMapping("/runs/{id}")
    WebDto.RunDetail run(@PathVariable("id") String id) throws SQLException, IOException {
        return service.run(id);
    }

    /** @param parameters 原始多值参数 @param name 期望的键 @param fallback 缺键时的默认值
     * @return 单个原值；重复键存在歧义，空串交给该参数自己的规则处理 */
    private static String parameter(MultiValueMap<String, String> parameters, String name, String fallback) {
        var values = parameters.get(name);
        if (values == null) return fallback;
        if (values.size() != 1) throw new WebCandidateQuery.InvalidParameter("同一查询参数只能出现一次：" + name);
        return values.getFirst();
    }
}
