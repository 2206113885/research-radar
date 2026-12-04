/* 将平台响应投影为科研资源元数据，隔离仓库身份、平台时间和本地筛选证据。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;

/** 一个公开仓库的可比较快照。fields 保存实际返回的白名单字段，未提供的值保持缺失。 */
record ResourceRecord(String stableId, String path, String url, Instant created, Instant modified,
                      ObjectNode fields) {
    /** 只允许平台仓库路径成分，避免把元数据里的 HTML 地址作为导航目标。 */
    private static boolean safePath(String path) {
        if (!path.matches("[A-Za-z0-9_.-]+(?:/[A-Za-z0-9_.-]+)?")) return false;
        return List.of(path.split("/")).stream().noneMatch(p -> p.equals(".") || p.equals(".."));
    }

    /** 返回 null 表示访问策略排除。缺失身份、时间或损坏的记录由上层计数。 */
    static ResourceRecord parse(ResourceSource source, JsonNode raw) throws IOException {
        boolean github = source == ResourceSource.GITHUB_REPOSITORY;
        if (!raw.isObject()) throw new IOException("记录结构异常");
        if (!raw.path("private").isBoolean() || raw.path("private").booleanValue()) return null;
        if (github && (!raw.path("fork").isBoolean() || raw.path("fork").booleanValue()
                || !raw.path("visibility").asText("public").equals("public"))) return null;
        if (!github && (!raw.path("gated").isBoolean() || raw.path("gated").booleanValue()
                || (!raw.path("disabled").isMissingNode() && !raw.path("disabled").isBoolean())
                || raw.path("disabled").asBoolean())) return null;
        String path = raw.path(github ? "full_name" : "id").asText("");
        if (!safePath(path) || (github && !path.contains("/"))) throw new IOException("仓库路径无效");
        if (github && (!raw.path("id").isIntegralNumber() || !raw.path("id").canConvertToLong()
                || raw.path("id").longValue() <= 0)) throw new IOException("数字仓库 ID 无效");
        // 后续 SQL 按数组展开标签，入库之前确认元素类型以免一条坏记录妨碍整页检索。
        var tags = raw.get(github ? "topics" : "tags");
        if (tags != null && !tags.isNull()) {
            if (!tags.isArray()) throw new IOException("标签字段需要数组");
            for (var tag : tags) if (!tag.isTextual()) throw new IOException("标签需要文本值");
        }
        String keys = github ? "id full_name name description topics created_at updated_at pushed_at default_branch fork archived private visibility stargazers_count license html_url"
                : "id _id author description tags createdAt lastModified sha downloads cardData citation private gated disabled";
        ObjectNode fields = HistoryDatabase.JSON.createObjectNode();
        for (String key : keys.split(" ")) if (raw.has(key)) fields.set(key, raw.get(key));
        try {
            Instant created = Instant.parse(raw.path(github ? "created_at" : "createdAt").asText(""));
            Instant modified = Instant.parse(raw.path(github ? "updated_at" : "lastModified").asText(""));
            if (github && raw.hasNonNull("pushed_at")) Instant.parse(raw.get("pushed_at").asText());
            return new ResourceRecord(github ? raw.get("id").asText() : path, path,
                    (github ? "https://github.com/" : "https://huggingface.co/datasets/") + path, created, modified, fields);
        } catch (DateTimeParseException invalid) { throw new IOException("平台时间无效", invalid); }
    }

    /** 每个命中必须同时有本地元数据文本和对应时间线索。标签模式要求精确相等。 */
    String match(ResourceSource.Query query, ScanWindow window) {
        String clue;
        if (query.mode().equals("created")) {
            if (!window.contains(created)) return null;
            clue = "仓库创建";
        } else if (query.mode().equals("pushed")) {
            if (!created.isBefore(window.start()) || !fields.hasNonNull("pushed_at")
                    || !window.contains(Instant.parse(fields.get("pushed_at").asText()))) return null;
            clue = "既有仓库近期推送";
        } else {
            if (!window.contains(created) && !window.contains(modified)) return null;
            clue = window.contains(created) ? "数据集仓库创建" : "数据集仓库近期修改";
        }
        String where = null;
        if (!query.mode().equals("tag")) {
            if (contains(path, query.term())) where = "仓库路径";
            else if (contains(fields.path("description").asText(""), query.term())) where = "描述";
        }
        var tags = fields.has("topics") ? fields.path("topics") : fields.path("tags");
        for (var tag : tags) {
            if (tag.isTextual() && (query.mode().equals("tag") ? tag.asText().equalsIgnoreCase(query.term())
                    : contains(tag.asText(), query.term()))) where = "标签";
        }
        return where == null ? null : clue + " · " + where + " · " + query.term();
    }

    /** 保留词序，以空格兼容仓库名中常见的连字符和下划线。 */
    private static boolean contains(String text, String term) {
        return normalize(text).contains(normalize(term));
    }

    private static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT).replace('-', ' ').replace('_', ' ');
    }
}
