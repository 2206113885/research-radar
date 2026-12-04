/* 关联证据模型及确定性提取。所有文本保留出处，正文中的命中始终保持提及语义。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;

/** 有向证据边。来源节点由工作台决定，目标可以是尚未入库的外部身份。 */
record RelationEvidence(Type type, String statement, String raw, RelationIdentity target, String excerpt, Origin origin) {
    /** 科研关系与证据强度分开表示；身份匹配或普通提及不升级为复现声明。 */
    enum Type { DATASET, REPRODUCTION, HUB_DATASET, SUPPLEMENT, CITATION, VERSION, MENTION, SAME_DOI, CLUE }
    /** 快照可为组/渠道/快照号、资源观察序号、版本元数据哈希或官方响应哈希。
     * PDF 页保留库内登记的 SHA-256 与物理页号。 */
    record Origin(String field, String snapshot, String pdfSha256, Integer page) {
        Origin field(String suffix) { return new Origin(field + suffix,snapshot,pdfSha256,page); }
    }

    /** 限定边界，排除其他域名的 URL 和藏在其他 URI 查询串里的标识。 */
    private static final Pattern TOKEN = Pattern.compile(
            "(?i)https?://[^\\s<>\\\"'`]+|(?<![\\w./])(?:doi:\\s*)?10\\.[0-9.]+/[^\\s<>\\\"'`]+"
            + "|(?<![\\w./])(?:arxiv:\\s*)?" + ArxivPaper.BASE_PATTERN + "(?:v[0-9]+)?(?![\\w/]|\\.[0-9])");
    /** 控制字符不可入 PostgreSQL 文本。原始证据字段在解析前单独校验。 */
    static boolean validText(String text) {
        return text != null && text.codePoints().noneMatch(c -> c == 0 || Character.getType(c) == Character.SURROGATE);
    }

    /** 从受控字段中抽出标识并保留命中附近的原文。每个段落独立处理，避免跨页造出引用。 */
    static void mentions(Collection<RelationEvidence> out, Type type, String text, Origin origin) {
        if (!validText(text)) return;
        var token = TOKEN.matcher(text);
        while (token.find()) {
            String raw = token.group();
            String candidate = punctuation(raw);
            var target = RelationIdentity.parse(candidate,null);
            // 外站地址只在显式关系字段留作待核实线索，普通正文里的外站不参与关联。
            if (target != null || candidate.matches("(?i)https?://(?:doi\\.org|arxiv\\.org|github\\.com|huggingface\\.co)(?:[/?:#]|$).*")) {
                String excerpt = text.substring(Math.max(0,token.start()-80),Math.min(text.length(),token.end()+80));
                if (validText(excerpt)) out.add(new RelationEvidence(type,"",raw,target,excerpt,origin));
            }
            if (out.size() > 4000) throw new IllegalStateException("本次关联证据超过 4000 条，请缩小输入范围");
        }
    }

    /** 去掉常见句末符号，保留标识本身成对的括号。原始匹配另行保存。 */
    private static String punctuation(String raw) {
        String value = raw.replaceFirst("[.,;:，。；：]+$","");
        while (value.endsWith("]") || value.endsWith(")")
                && value.chars().filter(c -> c == ')').count() > value.chars().filter(c -> c == '(').count()) {
            value = value.substring(0,value.length()-1).replaceFirst("[.,;:，。；：]+$","");
        }
        return value;
    }

    /** 结构化字段直接提供原文、平台和关系名，保留无效目标供人工核对。 */
    static void declare(Collection<RelationEvidence> out, Type type,String statement,
                        String raw,RelationIdentity.Kind expected,Origin origin) {
        if (validText(raw) && !raw.isBlank())
            out.add(new RelationEvidence(type,statement,raw,RelationIdentity.parse(raw,expected),raw,origin));
    }

    /** 将仓库字段分开处理。标签仅提供线索，citation 字段与描述分别保留。 */
    static void repository(Collection<RelationEvidence> out, JsonNode data, boolean hub, Origin origin) {
        mentions(out,Type.MENTION,data.path("description").asText(""),origin.field("/description"));
        var tags = data.path(hub ? "tags" : "topics");
        for (int i = 0; i < tags.size(); i++) {
            String tag = tags.get(i).asText("");
            if (tag.matches("(?i)(doi|arxiv):.*"))
                declare(out,Type.CLUE,"tag",tag,null,origin.field((hub ? "/tags/" : "/topics/") + i));
        }
        if (hub) {
            var card = data.path("cardData");
            for (String field : List.of("doi","arxiv")) {
                var item = card.path(field);
                var kind = field.equals("doi") ? RelationIdentity.Kind.DOI : RelationIdentity.Kind.ARXIV;
                if (item.isArray()) for (int i=0; i<item.size(); i++)
                    declare(out,Type.CLUE,field,item.get(i).asText(""),kind,origin.field("/cardData/" + field + "/" + i));
                if (item.isTextual()) declare(out,Type.CLUE,field,item.asText(),kind,origin.field("/cardData/" + field));
            }
            mentions(out,Type.CITATION,data.path("citation").asText(""),origin.field("/citation"));
            mentions(out,Type.CITATION,card.path("citation").asText(""),origin.field("/cardData/citation"));
            mentions(out,Type.MENTION,card.path("description").asText(""),origin.field("/cardData/description"));
        }
    }

    /** arXiv 作者在 comment 内明确标记 Code 或 Dataset 时才提升为发布声明。
     * 精确标签必须在句段起点，地址必须是该标签支持的平台。 */
    static void releaseLabels(Collection<RelationEvidence> out,String comment,Origin origin) {
        var label=Pattern.compile("(?i)(?:^|(?<=[.\\n;])\\s*)(Code|Replication package|Dataset):\\s*(https?://[^\\s<>]+)");
        var match=label.matcher(comment);
        while (match.find()) {
            String field=match.group(1);
            var target=RelationIdentity.parse(punctuation(match.group(2)),null);
            if (target==null) continue;
            var type=field.equalsIgnoreCase("Dataset") ? switch (target.kind()) {
                case HUB -> Type.HUB_DATASET;
                case DOI -> Type.DATASET;
                default -> Type.MENTION;
            } : target.kind()==RelationIdentity.Kind.GITHUB ? Type.REPRODUCTION : Type.MENTION;
            out.add(new RelationEvidence(type,field,match.group(2),target,match.group().strip(),origin));
        }
    }

    /** 保存平台方向名；类型只在证据字段提供足够依据时提升。 */
    static Type dataCiteType(String relation,JsonNode item,RelationIdentity target) {
        return switch (relation) {
            case "IsVersionOf","HasVersion","IsNewVersionOf","IsPreviousVersionOf" -> Type.VERSION;
            case "Cites","IsCitedBy","References","IsReferencedBy" -> Type.CITATION;
            case "IsSupplementTo","IsSupplementedBy" -> {
                if (target != null && target.kind()==RelationIdentity.Kind.HUB) yield Type.HUB_DATASET;
                if (target != null && target.kind()==RelationIdentity.Kind.ARXIV) yield Type.DATASET;
                String kind = item.path("resourceTypeGeneral").asText("");
                yield Set.of("Dataset","JournalArticle","Preprint","ConferencePaper","Text").contains(kind)
                        ? Type.DATASET : Type.SUPPLEMENT;
            }
            default -> Type.CLUE;
        };
    }

    /** @param content 精确输入文本 @return 稳定 SHA-256，用于去重和定位元数据版本。 */
    static String hash(String content) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
