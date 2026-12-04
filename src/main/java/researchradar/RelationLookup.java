/* 关联联网适配器。只根据结构化身份构造固定官方请求，并保留每次请求的状态。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

/** 小范围官方查找与 Crossref 搜索。成功回答证明目标身份，关系判断由证据层处理。 */
final class RelationLookup {
    /** 公开验证不要求凭据；各端点分别记录下一次允许请求的时间。 */
    enum Platform {
        ARXIV("https://export.arxiv.org",3000), DATACITE("https://api.datacite.org",1000),
        CROSSREF("https://api.crossref.org",1000), GITHUB("https://api.github.com",6500),
        HUB("https://huggingface.co",1000);
        final URI origin;
        final Duration interval;
        Platform(String origin,long millis) { this.origin=URI.create(origin); this.interval=Duration.ofMillis(millis); }
    }

    /** 界面和持久化共用明确状态，HTTP 查找成功只产生 TARGET_FOUND。 */
    enum State { EXTRACTED, UNVERIFIED, TARGET_FOUND, RELATION_VERIFIED, CONFLICT, UNAVAILABLE, INVALID, FAILED }
    /** 一次实际尝试的地址与状态。未收到响应使用网络诊断。 */
    record Attempt(String url,String status) {}
    /** 返回身份、显示标题、身份依据和检索语义。 */
    record Work(String kind,String identifier,String title,String url,String stableId) {}
    /** 操作的完整审计记录。查询字符串与结果一起持久化。 */
    record Result(State state,String message,String query,List<Attempt> attempts,List<Work> works,int added) {
        Result { attempts = List.copyOf(attempts); works = List.copyOf(works); }
    }
    /** 补充元数据可产生新边，原始快照不参与更新。 */
    record Found(Result result,List<RelationEvidence> edges) {}

    /** 每平台状态只在串行的查询线程中改变；同步也约束直接调用者。 */
    private final Map<Platform,Instant> next = new EnumMap<>(Platform.class);
    private final Map<Platform,URI> origins;
    private final Path arxivLock;
    private final Clock clock;
    private final Duration requestLimit;
    private final Duration totalLimit;

    /** 生产只允许枚举中的匿名端点。测试可注入回环及缩短限时。 */
    RelationLookup(Clock clock) { this(clock,Map.of(),ArxivAccess.DEFAULT_LOCK,Duration.ofSeconds(12),Duration.ofSeconds(40)); }

    RelationLookup(Clock clock, Map<Platform,URI> origins,Path arxivLock,Duration requestLimit,Duration totalLimit) {
        origins.forEach((p,uri) -> {
            if (!uri.equals(p.origin) && !("http".equals(uri.getScheme()) && "127.0.0.1".equals(uri.getHost())
                    && uri.getUserInfo()==null && uri.getRawQuery()==null && uri.getRawFragment()==null
                    && uri.getRawPath().isEmpty())) throw new IllegalArgumentException("官方查询端点无效");
        });
        this.origins=Map.copyOf(origins); this.arxivLock=arxivLock; this.clock=clock;
        this.requestLimit=requestLimit; this.totalLimit=totalLimit;
    }

    /** 优先查 DataCite，明确缺失时才查 Crossref；GitHub 改名用官方数字重定向核对。 */
    synchronized Found verify(RelationIdentity id,String expectedStable,boolean enrich) {
        return new Session().verify(id,expectedStable,enrich);
    }

    /** 按题名或关键词查询一页，按 DOI 使用单条接口。 */
    synchronized Result literature(String mode,String query) { return new Session().literature(mode,query); }

    /** 每次点击共享一次单调时限、最多两条 GET 及查询证据。 */
    private final class Session {
        private final long deadline = System.nanoTime() + totalLimit.toNanos();
        private final List<Attempt> attempts = new ArrayList<>();

        /** 传输时限覆盖响应正文。限速头保留到下一次操作，当前失败不自动补发。 */
        private HttpResponse<String> get(Platform platform,String path) throws IOException {
            if (attempts.size() >= 2) throw new IOException("请求预算已耗尽");
            var wait = Duration.between(clock.instant(),next.getOrDefault(platform,Instant.MIN));
            if (wait.isPositive()) {
                if (wait.toNanos() >= deadline-System.nanoTime()) throw new IOException("平台限速冷却超过任务时限");
                try { Thread.sleep(wait); }
                catch (InterruptedException stop) { Thread.currentThread().interrupt(); throw new IOException("限速等待已中断"); }
            }
            var duration = Duration.ofNanos(Math.min(requestLimit.toNanos(),deadline-System.nanoTime()));
            if (!duration.isPositive()) throw new IOException("查询总时限已到");
            URI target = origins.getOrDefault(platform,platform.origin).resolve(path);
            var request = HttpRequest.newBuilder(target).timeout(duration).header("User-Agent",MetadataHttpClient.USER_AGENT)
                    .header("Accept",platform==Platform.ARXIV ? "application/atom+xml"
                            : platform==Platform.GITHUB ? "application/vnd.github+json" : "application/json");
            if (platform==Platform.GITHUB) request.header("X-GitHub-Api-Version","2022-11-28");
            try (var client = HttpClient.newBuilder().connectTimeout(duration).followRedirects(HttpClient.Redirect.NEVER).build()) {
                var pending = client.sendAsync(request.build(),info -> new LimitedTextBody());
                try {
                    var response = pending.get(duration.toNanos(),TimeUnit.NANOSECONDS);
                    attempts.add(new Attempt(target.toString(),"HTTP " + response.statusCode()));
                    pace(platform,response);
                    return response;
                } catch (TimeoutException | ExecutionException failure) {
                    attempts.add(new Attempt(target.toString(),"完整响应超时或传输失败"));
                    throw new IOException("完整响应超时或传输失败");
                } catch (InterruptedException stopped) {
                    attempts.add(new Attempt(target.toString(),"已中断"));
                    Thread.currentThread().interrupt();
                    throw new IOException("官方查询已中断");
                } finally {
                    pending.cancel(true);
                    next.merge(platform,clock.instant().plus(platform.interval),(a,b) -> a.isAfter(b) ? a : b);
                }
            }
        }

        /** 按响应实际限速窗口延长间隔，下一次任务也遵守同一冷却。 */
        private void pace(Platform platform,HttpResponse<String> response) {
            var now = clock.instant();
            var headers = response.headers();
            var until = now.plus(platform.interval);
            var retry = now.plus(RequestBudget.retryDelay(headers.firstValue("Retry-After").orElse(""),now));
            if (retry.isAfter(until)) until=retry;
            if (platform==Platform.GITHUB && headers.firstValue("X-RateLimit-Remaining").orElse("").equals("0")) {
                try {
                    var reset=Instant.ofEpochSecond(Long.parseLong(headers.firstValue("X-RateLimit-Reset").orElse("0")));
                    if (reset.isAfter(until)) until=reset;
                } catch (RuntimeException invalid) { until=now.plusSeconds(60); }
            }
            if (platform==Platform.HUB) for (String line : headers.allValues("RateLimit")) {
                var matcher=java.util.regex.Pattern.compile("(?:^|;)\\s*r=0\\s*;\\s*t=([0-9]{1,9})").matcher(line);
                if (matcher.find()) {
                    var reset=now.plusSeconds(Long.parseLong(matcher.group(1)));
                    if (reset.isAfter(until)) until=reset;
                }
            }
            if (response.statusCode()==429 && until.equals(now.plus(platform.interval))) until=now.plusSeconds(60);
            next.put(platform,until);
        }

        /** 查询异常使用固定诊断，避免持久化远端报错正文。 */
        private Found verify(RelationIdentity id,String expectedStable,boolean enrich) {
            if (id==null) return found(State.INVALID,"标识无效","",List.of(),List.of());
            try {
                return switch (id.kind()) {
                    case DOI -> doi(id,enrich);
                    case ARXIV -> ArxivAccess.locked(arxivLock,() -> arxiv(id,enrich));
                    case GITHUB -> github(id,expectedStable,enrich);
                    case HUB -> hub(id,enrich);
                };
            } catch (IOException | IllegalArgumentException invalid) {
                String message = attempts.isEmpty() ? "限速、锁竞争或任务时限阻止本次请求" : "官方查询或响应结构校验失败";
                return found(State.FAILED,message,id.label(),List.of(),List.of());
            }
        }

        /** DataCite 的关系方向保留在每个 relatedIdentifier 的原始条目中。 */
        private Found doi(RelationIdentity id,boolean enrich) throws IOException {
            var response = get(Platform.DATACITE,"/dois/" + RelationIdentity.path(id.value()));
            if (response.statusCode()==404 && !enrich) {
                var result = literature("doi",id.value());
                return new Found(result,List.of());
            }
            if (response.statusCode()!=200) return failure(response,id);
            var item=json(response).at("/data/attributes");
            if (!sameDoi(id,item.path("doi"))) return conflict(id);
            List<RelationEvidence> edges = new ArrayList<>();
            if (enrich) {
                var origin = origin(response);
                var related = item.path("relatedIdentifiers");
                for (int i=0; i<related.size(); i++) {
                    var row=related.get(i);
                    var raw=row.path("relatedIdentifier").asText("");
                    var type=row.path("relatedIdentifierType").asText("");
                    var expected=switch (type) {
                        case "DOI" -> RelationIdentity.Kind.DOI;
                        case "arXiv" -> RelationIdentity.Kind.ARXIV;
                        default -> null;
                    };
                    var target=List.of("DOI","arXiv","URL").contains(type) ? RelationIdentity.parse(raw,expected) : null;
                    if (RelationEvidence.validText(raw) && !raw.isBlank()) {
                        String name=row.path("relationType").asText("");
                        edges.add(new RelationEvidence(RelationEvidence.dataCiteType(name,row,target),name,raw,target,
                                row.toString(),origin.field("#/data/attributes/relatedIdentifiers/" + i)));
                    }
                }
            }
            return found(State.TARGET_FOUND,"DataCite 返回相同 DOI",id.label(),
                    List.of(work("DOI_EXACT",id,item.path("titles").path(0).path("title").asText(""),"")),edges);
        }

        /** 复用元数据与 PDF 共用的 arXiv 许可、三秒间隔和跨进程冷却。 */
        private Found arxiv(RelationIdentity id,boolean enrich) throws IOException {
            var budget = new RequestBudget(totalLimit,System::nanoTime,clock,Thread::sleep,System.err);
            ArxivAccess.awaitInterval(budget);
            var response = get(Platform.ARXIV,"/api/query?id_list=" + MetadataHttpClient.encodeParameter(id.label()) + "&max_results=1");
            if (response.statusCode()!=200) {
                ArxivAccess.defer(arxivLock,response.headers().firstValue("Retry-After").orElse(
                        response.statusCode()==429 ? "60" : ""));
                return failure(response,id);
            }
            var atom=ArxivAtom.parse(response.body());
            var papers=atom.papers();
            if (papers.isEmpty()) return found(State.UNAVAILABLE,"官方结果为空",id.label(),List.of(),List.of());
            if (papers.size()!=1 || !papers.getFirst().baseId().equalsIgnoreCase(id.value())
                    || id.version()!=null && papers.getFirst().version()!=id.version()) return conflict(id);
            var edges=new ArrayList<RelationEvidence>();
            if (enrich && id.version()!=null) {
                var source=origin(response).field("#arxiv:comment");
                RelationEvidence.releaseLabels(edges,atom.comments().getFirst(),source);
            }
            return found(State.TARGET_FOUND,"arXiv 编号与查询一致",id.label(),
                    List.of(work(id.version()==null ? "ARXIV_BASE" : "ARXIV_VERSION",id,papers.getFirst().title(),"")),edges);
        }

        /** 只采纳官方返回的位置中的数字，随后重建固定 API 地址，交叉核对数字 ID。 */
        private Found github(RelationIdentity id,String expectedStable,boolean enrich) throws IOException {
            var response=get(Platform.GITHUB,"/repos/" + RelationIdentity.path(id.value()));
            String moved="";
            if (response.statusCode()==301) {
                String location=response.headers().firstValue("Location").orElse("");
                String prefix=origins.getOrDefault(Platform.GITHUB,Platform.GITHUB.origin) + "/repositories/";
                if (!location.startsWith(prefix) || !location.substring(prefix.length()).matches("[1-9][0-9]{0,18}"))
                    return conflict(id);
                moved=location.substring(prefix.length());
                response=get(Platform.GITHUB,"/repositories/" + moved);
            }
            if (response.statusCode()!=200) return failure(response,id);
            var item=json(response);
            var current=RelationIdentity.parse(item.path("full_name").asText(""),RelationIdentity.Kind.GITHUB);
            var number=item.path("id");
            String stable=number.asText("");
            if (current==null || !number.isIntegralNumber() || !number.canConvertToLong() || number.longValue()<=0
                    || (!moved.isEmpty() ? !moved.equals(stable) : !current.equals(id))
                    || expectedStable!=null && !stable.equals(expectedStable)) return conflict(id);
            if (!item.path("private").isBoolean() || item.path("private").booleanValue())
                return found(State.UNAVAILABLE,"仓库缺少公开访问证据",id.label(),List.of(),List.of());
            var edges = new ArrayList<RelationEvidence>();
            var works = List.of(work("REPOSITORY",current,item.path("full_name").asText(),stable));
            if (enrich) {
                RelationEvidence.repository(edges,item,false,origin(response));
                if (!moved.isEmpty()) return found(State.TARGET_FOUND,"已核对改名后的数字身份，README 留待另一次操作",
                        id.label(),works,edges);
                var readme=get(Platform.GITHUB,"/repos/" + RelationIdentity.path(current.value()) + "/readme");
                if (readme.statusCode()!=200) return found(State.TARGET_FOUND,"已核对仓库；README 返回 HTTP "
                        + readme.statusCode(),id.label(),works,edges);
                var file=json(readme);
                if (!file.path("encoding").asText("").equals("base64")) throw new IOException("README 编码未知");
                String text=new String(Base64.getDecoder().decode(file.path("content").asText("").replaceAll("\\s","")),
                        java.nio.charset.StandardCharsets.UTF_8);
                var readmeOrigin = origin(readme).field("#content");
                RelationEvidence.mentions(edges,RelationEvidence.Type.MENTION,text,readmeOrigin);
            }
            return found(State.TARGET_FOUND,"已核对 GitHub 数字仓库 ID",id.label(),works,edges);
        }

        /** Hub 路径精确核对；访问限制及内部身份均独立检查。 */
        private Found hub(RelationIdentity id,boolean enrich) throws IOException {
            var response=get(Platform.HUB,"/api/datasets/" + RelationIdentity.path(id.value()));
            if (response.statusCode()!=200) return failure(response,id);
            var item=json(response);
            if (!id.value().equals(item.path("id").asText(""))) return conflict(id);
            if (!item.path("private").isBoolean() || item.path("private").asBoolean()
                    || !item.path("gated").isBoolean() || item.path("gated").asBoolean() || item.path("disabled").asBoolean())
                return found(State.UNAVAILABLE,"Hub 未返回公开且无访问限制的数据集",id.label(),List.of(),List.of());
            var edges=new ArrayList<RelationEvidence>();
            if (enrich) RelationEvidence.repository(edges,item,true,origin(response));
            return found(State.TARGET_FOUND,"Hub Dataset 路径一致",id.label(),
                    List.of(work("DATASET_REPOSITORY",id,id.value(),item.path("_id").asText(""))),edges);
        }

        /** 严格区分 DOI 单条结果与平台相关度排序候选。 */
        private Result literature(String mode,String query) {
            try {
                boolean exact=mode.equals("doi");
                var id=exact ? RelationIdentity.parse(query,RelationIdentity.Kind.DOI) : null;
                if (exact && id==null) return found(State.INVALID,"DOI 标识无效",query,List.of(),List.of()).result();
                var path = exact ? "/works/" + RelationIdentity.path(id.value())
                        : "/works?rows=10&query." + (mode.equals("title") ? "title" : "bibliographic")
                        + "=" + MetadataHttpClient.encodeParameter(query);
                var response=get(Platform.CROSSREF,path);
                if (response.statusCode()!=200) return found(status(response),"Crossref HTTP " + response.statusCode(),
                        query,List.of(),List.of()).result();
                var message=json(response).path("message");
                if (exact && !sameDoi(id,message.path("DOI"))) return conflict(id).result();
                var items=exact ? List.of(message) : items(message.path("items"));
                var works=new ArrayList<Work>();
                for (var item : items) {
                    var match=RelationIdentity.parse(item.path("DOI").asText(""),RelationIdentity.Kind.DOI);
                    if (match!=null) works.add(work(exact ? "DOI_EXACT" : "TOPIC_CANDIDATE",match,
                            item.path("title").path(0).asText(""),""));
                }
                // 精确 DOI 的参考文献字段是平台记录的引文声明。只显示有 DOI 的前十条。
                if (exact && !works.isEmpty()) {
                    for (var reference : message.path("reference")) {
                        var cited=RelationIdentity.parse(reference.path("DOI").asText(""),RelationIdentity.Kind.DOI);
                        if (cited!=null) works.add(work("CITATION",cited,reference.path("article-title").asText(""),""));
                        if (works.size()==11) break;
                    }
                }
                return found(works.isEmpty() ? State.UNAVAILABLE : exact ? State.TARGET_FOUND : State.UNVERIFIED,
                        exact ? "Crossref DOI 精确匹配" : works.isEmpty() ? "本次查询未返回候选" : "Crossref 相关度候选",
                        query,works,List.of()).result();
            } catch (IOException invalid) {
                return found(State.FAILED,"Crossref 请求或响应校验失败",query,List.of(),List.of()).result();
            }
        }

        /** 响应只接受有限的结构；不使用其中的外部链接作为后续目标。 */
        private List<JsonNode> items(JsonNode nodes) throws IOException {
            if (!nodes.isArray() || nodes.size()>10) throw new IOException("Crossref 候选结构异常");
            var items = new ArrayList<JsonNode>();
            nodes.forEach(items::add);
            return items;
        }

        private Found conflict(RelationIdentity id) {
            return found(State.CONFLICT,"官方响应与所查身份冲突",id.label(),List.of(),List.of());
        }
        private Found failure(HttpResponse<String> response,RelationIdentity id) {
            return found(status(response),"官方响应 HTTP " + response.statusCode(),id.label(),List.of(),List.of());
        }
        private Found found(State state,String message,String query,List<Work> works,List<RelationEvidence> edges) {
            return new Found(new Result(state,message,query,attempts,works,0),List.copyOf(edges));
        }
    }

    /** 将寻址失败和平台不可用分开，限速仍为执行失败。 */
    private static State status(HttpResponse<String> response) {
        return response.statusCode()==404 || response.statusCode()==410 || response.statusCode()==401
                ? State.UNAVAILABLE : State.FAILED;
    }
    private static JsonNode json(HttpResponse<String> response) throws IOException {
        var result=HistoryDatabase.JSON.readTree(response.body());
        if (result==null || !result.isObject()) throw new IOException("官方 JSON 对象缺失");
        return result;
    }
    private static boolean sameDoi(RelationIdentity id,JsonNode response) {
        return id.equals(RelationIdentity.parse(response.asText(""),RelationIdentity.Kind.DOI));
    }
    private static Work work(String kind,RelationIdentity id,String title,String stable) {
        return new Work(kind,id.label(),title,id.url(),stable);
    }
    private static RelationEvidence.Origin origin(HttpResponse<String> response) {
        return new RelationEvidence.Origin(response.uri().toString(),RelationEvidence.hash(response.body()),null,null);
    }
}
