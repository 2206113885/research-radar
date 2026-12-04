/* 我的科研 REST。唯一文本写入口由本机过滤器显式放行，其余现有 POST 继续要求空正文。 */
package researchradar;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import static researchradar.KnowledgeTarget.invalid;

/** 只接受有限的编辑动作、元数据过滤项和已登记的 UUID。私有正文由 POST 传输。 */
@RestController
@RequestMapping("/api/v1/knowledge")
final class WebKnowledgeController {
    /** 精确路径常量也由 WebLocalRequestFilter 用于正文白名单。 */
    static final String EDIT_PATH="/api/v1/knowledge/edit";
    private static final int EXPORT_BYTES=2_000_000;
    /** 业务存储和写开关都由进程提供。 */
    private final KnowledgeStore store;
    private final boolean enabled;

    /** @param store 本地资料仓库 @param enabled 显式工作台写开关 */
    WebKnowledgeController(KnowledgeStore store,@Value("${radar.web.scan-enabled:false}") boolean enabled) {
        this.store=store; this.enabled=enabled;
    }

    /** @return 当前详情页目标的收藏状态。只按稳定键查询本地引用表。 */
    @GetMapping("/favorite")
    ResponseEntity<byte[]> favorite(@RequestParam("kind") String kind,@RequestParam("key") String key)
            throws SQLException,IOException {
        if (kind.length()>20 || key.length()>120) throw invalid("资料标识超限");
        return json(store.favorite(kind,key).put("enabled",enabled));
    }

    /** SQL 分页。只有收藏、项目和选题支持元数据检索。 */
    @GetMapping("/{section}")
    ResponseEntity<byte[]> list(@PathVariable("section") String section,
                                @RequestParam MultiValueMap<String,String> params) throws SQLException,IOException {
        var allowed=Set.of("q","kind","source","tag","page","sort","from","through");
        if (!allowed.containsAll(params.keySet()) || section.equals("notes") && params.containsKey("q"))
            throw invalid("检索字段无效");
        String term=WebController.parameter(params,"q",""),kind=WebController.parameter(params,"kind","");
        String source=WebController.parameter(params,"source",""),tag=WebController.parameter(params,"tag","");
        String sort=WebController.parameter(params,"sort","recent");
        if (term.length()>160 || term.indexOf(0)>=0 || kind.length()>20 || source.length()>32
                || !Set.of("recent","oldest").contains(sort)) throw invalid("检索参数无效");
        int page=WebService.number(WebController.parameter(params,"page","0"));
        var from=utcDate(WebController.parameter(params,"from",""),false);
        var until=utcDate(WebController.parameter(params,"through",""),true);
        if (from!=null && until!=null && !from.before(until) || !section.equals("favorites") && (from!=null || until!=null))
            throw invalid("收藏日期范围无效");
        var rows=store.list(section,term,kind,source,tag.isEmpty()?null:KnowledgeTarget.uuid(tag),sort.equals("oldest"),page,from,until);
        return json(rows.put("enabled",enabled));
    }

    /** 日期为 UTC，末日包含全天。只接受有界 ISO 日期。 */
    private static java.sql.Timestamp utcDate(String value,boolean followingDay) {
        if (value.isEmpty()) return null;
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw invalid("收藏日期需要有效的 UTC 日期");
        try {
            var date=java.time.LocalDate.parse(value);
            if (followingDay) date=date.plusDays(1);
            return java.sql.Timestamp.from(date.atStartOfDay().toInstant(java.time.ZoneOffset.UTC));
        } catch (java.time.DateTimeException invalid) { throw invalid("收藏日期需要有效的 UTC 日期"); }
    }

    /** @return 私有详情与明确分页的附属记录 */
    @GetMapping("/{section}/{id}")
    ResponseEntity<byte[]> detail(@PathVariable("section") String section,@PathVariable("id") UUID id,
                                 @RequestParam(name="page",defaultValue="0") String page) throws SQLException,IOException {
        return json(store.detail(section,id,WebService.number(page),false));
    }

    /** 一个范围清楚的受限 JSON 入口，读取预算独立于客户端的 Content-Length 声明。 */
    @PostMapping(value="/edit",consumes=MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<byte[]> edit(HttpServletRequest request) throws IOException,SQLException {
        var body=request.getInputStream().readNBytes(KnowledgeInput.MAX_BYTES+1);
        return json(store.edit(KnowledgeInput.parse(body)));
    }

    /** 只允许按项目或选题导出。下载文件名由类型和 UUID 决定。 */
    @GetMapping("/{section}/{id}/export")
    ResponseEntity<byte[]> export(@PathVariable("section") String section,@PathVariable("id") UUID id,
                                 @RequestParam(name="format",defaultValue="json") String format)
            throws IOException,SQLException {
        if (!Set.of("projects","opportunities").contains(section) || !Set.of("json","markdown").contains(format))
            throw invalid("导出对象或格式无效");
        var detail=store.detail(section,id,0,true);
        if (format.equals("json"))
            return attachment(HistoryDatabase.JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(detail),MediaType.APPLICATION_JSON,id,"json");
        return attachment(KnowledgeMarkdown.render(detail).getBytes(StandardCharsets.UTF_8),
                new MediaType("text","plain",StandardCharsets.UTF_8),id,"md");
    }

    /** 私有响应和导出均禁用缓存。 */
    private static ResponseEntity<byte[]> json(Object value) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON)
                .body(HistoryDatabase.JSON.writeValueAsBytes(value));
    }

    /** 过大时拒绝整体导出，避免无提示截断研究资料。 */
    private static ResponseEntity<byte[]> attachment(byte[] bytes,MediaType format,UUID id,String extension) {
        if (bytes.length>EXPORT_BYTES) throw invalid("导出超过 2,000,000 字节");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(format)
                .header("Content-Disposition","attachment; filename=\"research-"+id+"."+extension+"\"").body(bytes);
    }
}
