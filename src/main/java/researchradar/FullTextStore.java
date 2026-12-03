/* 全文证据仓库。指定版本的元数据、下载证据、页码和文字沿同一复合身份读取。 */
package researchradar;

import java.io.IOException;
import java.nio.file.*;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

/** 管理跨文件和 PostgreSQL 的发布次序。库提交前崩溃留下孤立文件，下次明确报告冲突。 */
final class FullTextStore {
    /** 状态和溯源数据一起落库，路径仅保存服务端生成的相对文件名。时间均为 UTC。 */
    record Evidence(String state, String downloadState, String receivedSha256, String url, String fetchedAt, String filename, long bytes, String sha256,
                    String parser, String parsedAt, Integer pages, int extracted, int blank, int characters, String license) {}
    /** 模型 3 也可读指定版本摘要。integrity 说明文件与库内记录的当前核对结果。 */
    record Detail(ArxivPaper paper, String verifiedPdfUrl, boolean supported, Evidence evidence, String integrity) {}
    /** 后续 Java 分析模块可按物理页码读取，记录携带完整输入身份。 */
    record Page(String baseId, int version, String sha256, String parser, int page, String text, int characters, boolean blank) {}

    /** 数据库连接只使用本机进程配置。 */
    private final Map<String,String> env;
    /** 复用论文模块现有的事务模式、模型检查和 SQL 时限。 */
    private final PaperStore papers;
    /** 文件定位、字节预算和版本目标校验由缓存组件负责。 */
    private final PdfCache cache;

    /** @param env 只读的进程连接配置 @param cache 固定私有目录及下载器 */
    FullTextStore(Map<String,String> env, PdfCache cache) {
        this.env = Map.copyOf(env);
        this.papers = new PaperStore(env);
        this.cache = cache;
    }

    /** 设置同一事务的命名空间和读写模式，准备失败时由本方法释放连接。 */
    private Connection open(boolean readOnly) throws SQLException {
        var c = DatabaseCommand.connect(env);
        try { papers.prepare(c,readOnly); return c; }
        catch (SQLException | RuntimeException failure) { c.close(); throw failure; }
    }

    /** 精确主键读取并与 JSON 内部身份交叉核对。缺版本直接返回 404。 */
    private static ArxivPaper version(Connection c, String id, int v) throws SQLException, IOException {
        try (var s = c.prepareStatement("SELECT metadata FROM paper_version WHERE base_id=? AND version=?")) {
            s.setString(1,id);
            s.setInt(2,v);
            try (var r = s.executeQuery()) {
                if (!r.next()) throw new NoSuchElementException();
                var p = HistoryDatabase.JSON.readValue(r.getString(1),ArxivPaper.class);
                if (!id.equals(p.baseId()) || v != p.version()) throw new IOException("库内论文版本身份冲突");
                return p;
            }
        }
    }

    /** 旧库只查询元数据；本方法绝不尝试隐式升级。 */
    private static boolean supported(Connection c) throws SQLException {
        try (var s = c.createStatement(); var r = s.executeQuery("SELECT format_version FROM migration_state WHERE singleton")) {
            r.next();
            return r.getInt(1) >= 4;
        }
    }

    /** 从双重校验过的主键读取并核对关系键和 JSON 中的摘要。 */
    private static Evidence evidence(Connection c, ArxivPaper paper) throws SQLException, IOException {
        try (var s = c.prepareStatement("SELECT sha256,evidence FROM paper_fulltext WHERE base_id=? AND version=?")) {
            s.setString(1,paper.baseId());
            s.setInt(2,paper.version());
            try (var r = s.executeQuery()) {
                if (!r.next()) return null;
                var e = HistoryDatabase.JSON.readValue(r.getString(2),Evidence.class);
                if (!Objects.equals(e.sha256(),r.getString(1))) throw new IOException("库内全文哈希冲突");
                return e;
            }
        }
    }

    /** 缺失、孤立和内容变化分别返回诊断；校验本身不会创建目录或触发联网。 */
    private String integrity(ArxivPaper p, Evidence e) throws IOException {
        Path file = cache.file(p);
        if (e == null || e.sha256() == null)
            return Files.exists(file,LinkOption.NOFOLLOW_LINKS) ? "存在未登记的缓存文件" : "";
        if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)) return "已登记的缓存文件缺失";
        if (!file.getFileName().toString().equals(e.filename()) || Files.size(file) != e.bytes()
                || !e.sha256().equals(cache.hash(file))) return "缓存文件与登记证据不一致";
        return "";
    }

    /** 在一个可重复读事务中读取版本详情。
     * @param id arXiv 基础编号 @param v 已保存版本
     * @return 该版本的论文、缓存证据和当前文件核对结果
     * @throws SQLException 连接、模型或查询失败 @throws IOException 证据无法读取 */
    Detail detail(String id, int v) throws SQLException, IOException {
        try (var c = open(true)) {
            var p = version(c,id,v);
            boolean ok = supported(c);
            var e = ok ? evidence(c,p) : null;
            return new Detail(p,p.verifiedPdfUrl(),ok,e,ok ? integrity(p,e) : "");
        }
    }

    /** 读取一页前核验 PDF 与解析依据一致，异常状态不能作为正文交付。 */
    Page page(String id, int v, int n) throws SQLException, IOException {
        try (var c = open(true)) {
            var p = version(c,id,v);
            if (!supported(c)) throw new SQLException("全文需要模型 4","P0043");
            var e = evidence(c,p);
            if (e == null || n < 1 || n > e.extracted()) throw new NoSuchElementException();
            if (!integrity(p,e).isEmpty()) throw new IOException("缓存完整性异常");
            try (var s = c.prepareStatement("SELECT body FROM paper_text_page WHERE base_id=? AND version=? AND sha256=? AND page=?")) {
                s.setString(1,id);
                s.setInt(2,v);
                s.setString(3,e.sha256());
                s.setInt(4,n);
                try (var r = s.executeQuery()) {
                    if (!r.next()) throw new IOException("登记页缺失");
                    String text = r.getString(1);
                    return new Page(id,v,e.sha256(),e.parser(),n,text,text.codePointCount(0,text.length()),text.isBlank());
                }
            }
        }
    }

    /** 在同一个可重复读快照中核对一次缓存，按物理页顺序取得分析输入。
     * 两端均为零表示完整正文。任何缺页、越界或缓存冲突均在调用模型之前中止。 */
    PaperAnalysis.Source analysisInput(String id,int v,String mode,int first,int last) throws SQLException,IOException {
        try (var c=open(true)) {
            var p=version(c,id,v);
            if(mode.equals("abstract") && first==0 && last==0)
                return PaperAnalysis.source(new PaperAnalysis.Snapshot(p,mode,null,null,0,Map.of()));
            if(!mode.equals("full") || !supported(c)) throw new PlanHttp.Failure("分析范围无效");
            var e=evidence(c,p);
            if(e==null || e.sha256()==null || e.extracted()<1 || e.pages()==null || e.pages()!=e.extracted())
                throw new PlanHttp.Failure("请先获取可读全文");
            if(!integrity(p,e).isEmpty()) throw new PlanHttp.Failure("缓存完整性异常");
            if(first==0 && last==0) { first=1; last=e.extracted(); }
            if(first<1 || last<first || last>e.extracted()) throw new PlanHttp.Failure("分析页码越界");
            var pages=new LinkedHashMap<Integer,String>();
            try (var q=c.prepareStatement("SELECT page,body FROM paper_text_page WHERE base_id=? AND version=? AND sha256=? AND page BETWEEN ? AND ? ORDER BY page")) {
                q.setString(1,id); q.setInt(2,v); q.setString(3,e.sha256()); q.setInt(4,first); q.setInt(5,last);
                try(var rows=q.executeQuery()) {
                    while(rows.next()) pages.put(rows.getInt(1),rows.getString(2));
                }
            }
            if(pages.size()!=last-first+1 || pages.values().stream().allMatch(String::isBlank))
                throw new PlanHttp.Failure("范围内正文缺失或全为空白");
            return PaperAnalysis.source(new PaperAnalysis.Snapshot(p,mode,e.sha256(),e.parser(),e.pages(),pages));
        }
    }

    /** 单版本咨询锁跨工作台进程序列化。命中缓存只核验，未发布的失败可再次显式提交。
     * @param id 基础编号 @param v 指定版本 @param stage 在服务器线程中通知解析阶段开始
     * @throws SQLException 数据库尚未升级或提交失败 @throws IOException 缓存异常或身份无法通过校验 */
    void fetch(String id, int v, Consumer<String> stage) throws SQLException, IOException {
        try (var c = open(false)) {
            if (!supported(c)) throw new SQLException("全文需要模型 4","P0043");
            try (var s = c.prepareStatement("SELECT pg_try_advisory_xact_lock(hashtext(current_schema() || ?),?)")) {
                s.setString(1,id);
                s.setInt(2,v);
                try (var r = s.executeQuery()) {
                    r.next();
                    if (!r.getBoolean(1)) throw new IOException("该版本正在获取");
                }
            }
            var p = version(c,id,v);
            var target = cache.target(p);
            var old = evidence(c,p);
            var problem = integrity(p,old);
            if (!problem.isEmpty()) throw new IOException(problem);
            if (old != null && old.sha256()!=null) return;
            Path temp = cache.temporary(".pdf");
            try {
                var values = List.<String>of();
                String getting = "获取失败";
                Evidence next;
                String acquired = null, receivedHash = null;
                long received = 0;
                try {
                    cache.download(p,temp);
                    acquired = Instant.now().toString();
                    received = Files.size(temp);
                    receivedHash = cache.hash(temp);
                    stage.accept("正在解析");
                    getting = "解析失败";
                    var output = cache.temporary(".json");
                    PdfExtraction.Result result;
                    try { result = PdfExtraction.isolated(temp,output); }
                    finally { Files.deleteIfExists(output); }
                    values = result.texts();
                    int blank = (int) values.stream().filter(String::isBlank).count();
                    int chars = values.stream().mapToInt(t -> t.codePointCount(0,t.length())).sum();
                    Path file = cache.file(p);
                    if (!receivedHash.equals(cache.hash(temp))) throw new IOException("PDF 在解析期间发生变化");
                    next = new Evidence(result.state(),"已缓存",receivedHash,target.toString(),acquired,file.getFileName().toString(),
                            received,receivedHash,result.parser(),Instant.now().toString(),
                            result.pages(),values.size(),blank,chars,"未知");
                    // 原子新增目录项。若另一目录使用者已发布同版本文件，这里失败并保留旧文件。
                    Files.createLink(file,temp);
                } catch (IOException failure) {
                    values = List.of();
                    next = new Evidence(getting + "：" + diagnostic(failure),
                            acquired == null ? "下载未完成" : "已接收，未发布",receivedHash,target.toString(),acquired,null,
                            received,null,null,null,null,0,0,0,"未知");
                }
                save(c,p,next,values);
                c.commit();
            } finally { Files.deleteIfExists(temp); }
        }
    }

    /** 仅公开受控的下载和解析理由，文件系统内部路径与底层连接细节不回显。 */
    private static String diagnostic(IOException failure) {
        String reason = Objects.toString(failure.getMessage(),"");
        if (failure instanceof java.net.http.HttpTimeoutException) return "响应超时";
        if (reason.startsWith("PDF ") || reason.startsWith("文件不是") || reason.startsWith("arXiv ")
                || reason.startsWith("本 JVM") || reason.startsWith("另一进程")) return reason;
        return "传输、文件读写或解析未完成（" + failure.getClass().getSimpleName() + "）";
    }

    /** 摘要和全部页在同一事务中发布。冲突更新只允许替换先前的失败证据。 */
    private static void save(Connection c, ArxivPaper p, Evidence e, List<String> texts) throws SQLException, IOException {
        try (var s = c.prepareStatement("""
                INSERT INTO paper_fulltext VALUES (?,?,?,?::jsonb) ON CONFLICT (base_id,version)
                DO UPDATE SET sha256=excluded.sha256,evidence=excluded.evidence WHERE paper_fulltext.sha256 IS NULL
                """)) {
            s.setString(1,p.baseId());
            s.setInt(2,p.version());
            s.setString(3,e.sha256());
            s.setString(4,HistoryDatabase.JSON.writeValueAsString(e));
            if (s.executeUpdate()!=1) throw new SQLException("同一版本已有全文证据");
        }
        try (var s = c.prepareStatement("INSERT INTO paper_text_page VALUES (?,?,?,?,?)")) {
            for (int i=0; i<texts.size(); i++) {
                s.setString(1,p.baseId());
                s.setInt(2,p.version());
                s.setString(3,e.sha256());
                s.setInt(4,i+1);
                s.setString(5,texts.get(i));
                s.addBatch();
            }
            s.executeBatch();
        }
    }
}
