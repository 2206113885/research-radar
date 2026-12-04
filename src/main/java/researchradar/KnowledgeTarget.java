/* 科研资料引用解析。只在本机 PostgreSQL 验证已存在的业务键，并构造工作台内导航。 */
package researchradar;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/** 类型决定业务键、定位 SQL 和链接。客户提供的标题及地址不参与建档。 */
record KnowledgeTarget(String kind, String key, String title, String source, String href) {
    /** 原论文基础号允许旧式类别斜杠，版本链接使用工作台已有的波浪号编码。 */
    private static String paperPath(String base, int version) { return "/papers/" + base.replace('/', '~') + "/" + version; }

    /** @return 带正确工作台路由的资源所有者链接 */
    private static String owner(String value) {
        if (value.matches("candidate:[0-9]{1,10}")) return "/candidates/" + value.substring(10);
        if (value.matches("resource:[0-9]{1,19}")) return "/resources/" + value.substring(9);
        throw invalid("报告的资源标识无效");
    }

    /** @param connection 已选择项目 schema 的同一事务 @param kind 资料类型 @param key 规范业务键
     * @return 经业务表验证的标题、平台与定位信息 */
    static KnowledgeTarget resolve(Connection connection, String kind, String key) throws SQLException {
        var parts = key.split(":", -1);
        return switch (kind) {
            case "PAPER", "PAPER_VERSION" -> {
                boolean fixed = kind.equals("PAPER_VERSION");
                if (parts.length != (fixed ? 2 : 1) || !parts[0].matches(ArxivPaper.BASE_PATTERN))
                    throw invalid("论文标识无效");
                int version = fixed ? index(parts[1]) : 0;
                if (fixed && version == 0) throw invalid("论文版本从 1 开始");
                try (var q = connection.prepareStatement("""
                        SELECT metadata->>'title', version FROM paper_version
                        WHERE base_id=? AND (?=0 OR version=?) ORDER BY version DESC LIMIT 1
                        """)) {
                    q.setString(1, parts[0]); q.setInt(2, version); q.setInt(3, version);
                    try (var row = q.executeQuery()) {
                        if (!row.next()) throw invalid("论文或版本不存在");
                        String href = fixed ? paperPath(parts[0], version) : "/papers?" + parameter("base", parts[0]);
                        yield new KnowledgeTarget(kind, key, row.getString(1), "ARXIV", href);
                    }
                }
            }
            case "CANDIDATE", "SNAPSHOT" -> {
                boolean fixed = kind.equals("SNAPSHOT");
                if (parts.length != (fixed ? 3 : 1)) throw invalid("数据集标识无效");
                int group = index(parts[0]);
                int source = fixed ? index(parts[1]) : 0, snapshot = fixed ? index(parts[2]) : 0;
                try (var q = connection.prepareStatement("""
                        SELECT m.metadata->'titles'->>0,e.channel
                        FROM metadata_snapshot m JOIN source_evidence e USING(g,s)
                        WHERE m.g=? AND m.s=? AND m.n=?
                        """)) {
                    q.setInt(1,group); q.setInt(2,source); q.setInt(3,snapshot);
                    try (var row = q.executeQuery()) {
                        if (!row.next()) throw invalid("数据集或固定快照不存在");
                        yield new KnowledgeTarget(kind,key,row.getString(1),row.getString(2),"/candidates/"+group+
                                (fixed ? "?" + parameter("snapshot", source + ":" + snapshot) : ""));
                    }
                }
            }
            case "RESOURCE", "OBSERVATION" -> {
                boolean fixed = kind.equals("OBSERVATION");
                if (parts.length != (fixed ? 2 : 1)) throw invalid("仓库标识无效");
                long id = number(parts[0]);
                try (var q = connection.prepareStatement(fixed
                        ? "SELECT o.snapshot->>'path',i.source FROM resource_observation o JOIN resource_identity i ON i.id=o.resource_id WHERE i.id=? AND o.seq=?"
                        : "SELECT latest->>'path',source FROM resource_identity WHERE id=?")) {
                    q.setLong(1,id);
                    if (fixed) q.setLong(2,number(parts[1]));
                    try (var row = q.executeQuery()) {
                        if (!row.next()) throw invalid("仓库或固定观察不存在");
                        yield new KnowledgeTarget(kind,key,row.getString(1),row.getString(2),
                                "/resources/" + id + (fixed ? "?observation=" + parts[1] : ""));
                    }
                }
            }
            case "PAPER_ANALYSIS" -> {
                try (var q = connection.prepareStatement("SELECT base_id,version FROM paper_analysis WHERE id=?")) {
                    q.setObject(1, uuid(key));
                    try (var row = q.executeQuery()) {
                        if (!row.next()) throw invalid("论文分析不存在");
                        String paper = row.getString(1); int version = row.getInt(2);
                        yield new KnowledgeTarget(kind,key,paper+" v"+version+" 论文分析","ARXIV",
                                paperPath(paper,version)+"?analysis="+key);
                    }
                }
            }
            case "DATA_FILE", "EDA" -> {
                boolean eda = kind.equals("EDA");
                String query = eda
                        ? """
                          SELECT p.owner_key, f.payload::jsonb->>'name' FROM data_profile p
                          JOIN data_file f ON f.id=p.file_id AND f.owner_key=p.owner_key WHERE p.id=?
                          """
                        : "SELECT owner_key,payload::jsonb->>'name' FROM data_file WHERE id=?";
                try (var q = connection.prepareStatement(query)) {
                    q.setObject(1, uuid(key));
                    try (var row = q.executeQuery()) {
                        if (!row.next()) throw invalid("数据文件或 EDA 报告不存在");
                        String owner = row.getString(1);
                        yield new KnowledgeTarget(kind,key,row.getString(2),source(connection,owner),owner(owner)+"?"
                                + parameter("data", (eda ? "reports:" : "files:") + key));
                    }
                }
            }
            case "EVALUATION" -> {
                try (var q = connection.prepareStatement("SELECT owner_key,resource_version FROM research_evaluation WHERE id=?")) {
                    q.setObject(1,uuid(key));
                    try (var row = q.executeQuery()) {
                        if (!row.next()) throw invalid("科研评价报告不存在");
                        yield new KnowledgeTarget(kind,key,row.getString(2),source(connection,row.getString(1)),
                                "/research?report="+key+"&"+parameter("resource",row.getString(1)));
                    }
                }
            }
            default -> throw invalid("资料类型无效");
        };
    }

    /** 通过所属对象定位报告的来源，不把内部报告类型误当平台。 */
    private static String source(Connection connection,String owner) throws SQLException {
        owner(owner);
        boolean candidate = owner.startsWith("candidate:");
        try (var q = connection.prepareStatement(candidate
                ? "SELECT channel FROM source_evidence WHERE g=? ORDER BY s LIMIT 1"
                : "SELECT source FROM resource_identity WHERE id=?")) {
            q.setLong(1,number(owner.split(":")[1]));
            try (var row = q.executeQuery()) {
                if (!row.next()) throw invalid("报告的所属资源不存在");
                return row.getString(1);
            }
        }
    }

    /** @return 只从受控的参数名与编码值生成导航。 */
    private static String parameter(String name, String value) {
        return name+"="+URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /** 整数要求唯一规范写法，防止前导零产生第二个收藏身份。 */
    static long number(String text) {
        if (!text.matches("0|[1-9][0-9]{0,18}")) throw invalid("数字标识无效");
        try { return Long.parseLong(text); }
        catch (NumberFormatException invalid) { throw invalid("数字标识超出范围"); }
    }

    /** @return PostgreSQL 整数列可表示的索引 */
    static int index(String text) {
        long result = number(text);
        if (result > Integer.MAX_VALUE) throw invalid("索引超出范围");
        return (int) result;
    }

    /** @return 标准小写 UUID，避免 PostgreSQL 或 Java 接受不规范的等价值 */
    static UUID uuid(String text) {
        if (!text.matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")) throw invalid("UUID 标识无效");
        return UUID.fromString(text);
    }

    /** 参数失败只使用固定消息。 */
    static WebCandidateQuery.InvalidParameter invalid(String text) { return new WebCandidateQuery.InvalidParameter(text); }
}
