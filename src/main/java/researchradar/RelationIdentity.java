/* 关联标识模块。将外来引用转成可比较身份及固定的用户入口。 */
package researchradar;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/** DOI、预印本和仓库具有不同的等价规则；原文由证据对象独立持有。 */
record RelationIdentity(Kind kind, String value, Integer version) {
    /** 类型参与身份比较，避免相同路径的 GitHub 与 Hub 被合并。 */
    enum Kind { DOI, ARXIV, GITHUB, HUB }

    /** 版本单独保存，空版本永远表示基础身份。 */
    private static final Pattern ARXIV = Pattern.compile("(" + ArxivPaper.BASE_PATTERN + ")(?:v([1-9][0-9]{0,9}))?");
    /** 路径仅允许平台仓库名称字符，禁止空段、端口及路径遍历。 */
    private static final Pattern REPOSITORY = Pattern.compile("[A-Za-z0-9_.-]{1,100}/[A-Za-z0-9_.-]{1,100}");

    /** @param raw 单个 DOI、arXiv 编号或官方 URL
     * @param expected 裸仓库路径须由字段提供平台，其他类型可从语法判断
     * @return 比较身份，无效或与声明类型冲突时返回 null */
    static RelationIdentity parse(String raw, Kind expected) {
        if (raw == null || raw.isBlank() || raw.length() > 512) return null;
        String value = raw.strip();
        RelationIdentity result;
        if (value.regionMatches(true,0,"https://",0,8) || value.regionMatches(true,0,"http://",0,7)) {
            try { result = fromUrl(URI.create(value)); }
            catch (IllegalArgumentException invalid) { return null; }
        } else if (expected == Kind.GITHUB || expected == Kind.HUB) {
            result = repository(expected,value);
        } else {
            if (value.regionMatches(true,0,"doi:",0,4)) value = value.substring(4).strip();
            if (value.regionMatches(true,0,"arxiv:",0,6)) value = value.substring(6).strip();
            result = doi(value);
            if (result == null) result = arxiv(value);
        }
        return result != null && (expected == null || expected == result.kind) ? result : null;
    }

    /** 只解释列出的平台地址。子页可证明出现了仓库路径，仍只导航到仓库主页。 */
    private static RelationIdentity fromUrl(URI uri) {
        if (uri.getHost() == null || uri.getUserInfo() != null || uri.getPort() != -1) return null;
        String path = uri.getPath();
        if (path == null || path.length() <= 1 || path.indexOf('\uFFFD') >= 0) return null;
        return switch (uri.getHost().toLowerCase(Locale.ROOT)) {
            case "doi.org", "dx.doi.org" -> doi(path.substring(1));
            case "arxiv.org", "export.arxiv.org" -> {
                if (!path.startsWith("/abs/") && !path.startsWith("/pdf/") && !path.startsWith("/html/")) yield null;
                String id = path.substring(path.indexOf('/',1) + 1);
                if (path.startsWith("/pdf/") && id.endsWith(".pdf")) id = id.substring(0,id.length()-4);
                yield arxiv(id);
            }
            case "github.com" -> urlRepository(Kind.GITHUB,path.substring(1));
            case "huggingface.co" -> path.startsWith("/datasets/") ? urlRepository(Kind.HUB,path.substring(10)) : null;
            default -> null;
        };
    }

    /** 从常见官方子页提取仓库名，显式拒绝其他站点路由。 */
    private static RelationIdentity urlRepository(Kind kind,String path) {
        var parts = path.split("/");
        if (parts.length < 2 || parts.length > 2 && !parts[2].matches(
                kind == Kind.GITHUB ? "tree|blob|releases|issues|pull|commit|wiki|actions" : "tree|blob|resolve|viewer")) return null;
        return repository(kind,parts[0] + "/" + parts[1]);
    }

    /** GitHub 路径大小写等价，Hub 路径沿用现有仓库身份的原始大小写。 */
    private static RelationIdentity repository(Kind kind,String path) {
        if (!REPOSITORY.matcher(path).matches()) return null;
        for (String part : path.split("/")) if (part.equals(".") || part.equals("..")) return null;
        return new RelationIdentity(kind,kind == Kind.GITHUB ? path.toLowerCase(Locale.ROOT) : path,null);
    }

    /** 复用旧 DOI 名称比较；保留常见的标点，只拒绝不能安全用作查找键的字符与路径段。 */
    private static RelationIdentity doi(String value) {
        if (!DoiIdentity.isName(value) || value.matches(".*[<>\\\"|\\\\].*")) return null;
        for (String segment : value.split("/",-1)) if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) return null;
        return new RelationIdentity(Kind.DOI,DoiIdentity.key(value),null);
    }

    /** 解析新旧编号；整数溢出与零版本均为无效。 */
    private static RelationIdentity arxiv(String value) {
        var m = ARXIV.matcher(value);
        if (!m.matches()) return null;
        try {
            return new RelationIdentity(Kind.ARXIV,m.group(1).toLowerCase(Locale.ROOT),
                    m.group(2) == null ? null : Integer.valueOf(m.group(2)));
        } catch (NumberFormatException invalid) { return null; }
    }

    /** 版本化引用和基础身份生成不同的键。 */
    String label() { return version == null ? value : value + "v" + version; }

    /** 生成数据库文本比较键，平台类型与值的分隔符固定。 */
    String key() { return kind + ":" + label(); }

    /** 按段编码一次，斜线只表示平台路径的分隔符。 */
    static String path(String value) {
        return String.join("/",java.util.Arrays.stream(value.split("/")).map(MetadataHttpClient::encodeParameter).toList());
    }

    /** 可信平台入口仅由已规范化标识构造。 */
    String url() {
        return switch (kind) {
            case DOI -> "https://doi.org/" + path(value);
            case ARXIV -> "https://arxiv.org/abs/" + path(label());
            case GITHUB -> "https://github.com/" + path(value);
            case HUB -> "https://huggingface.co/datasets/" + path(value);
        };
    }
}
