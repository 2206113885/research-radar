/* DuckDB 分析子进程。固定 SQL 仅处理经父进程核验的临时副本，向数据库交付有界统计。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** 封装 JDBC 设置、解析与统计。以实际额外一行判断前缀范围，嵌套字段保留解析类型。 */
public final class DuckDataProfile {
    /** 这些限制同时进入每份报告，避免读者将顺序前缀解释为随机样本。 */
    static final int ROWS=100_000, COLUMNS=200, PREVIEW=20, TOP=10, SECONDS=45;
    static final int OUTPUT_BYTES=8*1024*1024;
    static final String DRIVER="DuckDB JDBC 2.0.1.0";
    private static final String MEMORY="256 MiB";
    private static final Set<String> SE_NAMES=Set.of("repository","repo","commit","sha","pull_request","issue",
            "model","agent","harness","task","run","trajectory","timestamp","duration","success","failure",
            "tool","action","label","category","language");
    private DuckDataProfile() {}

    /** 独立入口只接受由父进程选定的路径与格式，所有诊断均脱敏。 */
    public static void main(String[] args) {
        ObjectNode result;
        try {
            result=profile(Path.of(args[0]),args[1],ROWS);
        } catch (DataProblem problem) {
            result=failed(problem.getMessage());
        } catch (SQLException failure) {
            String message=Objects.toString(failure.getMessage(),"");
            result=failed(message.contains("Out of Memory") ? "DuckDB 内存预算不足" : "文件结构、解析类型或统计查询失败");
        } catch (IOException | RuntimeException failure) {
            result=failed("读取分析副本失败");
        }
        try {
            byte[] body=HistoryDatabase.JSON.writeValueAsBytes(result);
            if (body.length>OUTPUT_BYTES) body=HistoryDatabase.JSON.writeValueAsBytes(failed("统计输出超过预算"));
            System.out.write(body);
        } catch (IOException failure) {
            System.exit(1);
        }
    }

    /** @param file 子进程私有目录中的单个文件 @param format 白名单后缀 @return 报告或有界失败诊断 */
    static JsonNode isolated(Path file,String format) throws IOException {
        String main=DuckDataProfile.class.getName();
        // 子进程切到私有目录。父进程以相对路径启动 Web JAR 时也要解析到同一构件。
        String classpath=String.join(File.pathSeparator,Arrays.stream(System.getProperty("java.class.path")
                .split(java.util.regex.Pattern.quote(File.pathSeparator),-1))
                .map(entry -> Path.of(entry).toAbsolutePath().normalize().toString()).toList());
        var args=new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-Xmx128m","-XX:+ExitOnOutOfMemoryError","-Djava.io.tmpdir="+file.getParent(),"-cp",classpath));
        if (DuckDataProfile.class.getClassLoader().getClass().getName().startsWith("org.springframework.boot.loader.")) {
            args.add("-Dloader.main="+main);
            main="org.springframework.boot.loader.launch.PropertiesLauncher";
        }
        args.addAll(List.of(main,file.toString(),format));
        Path output=Files.createTempFile(file.getParent(),"report-",".json");
        var builder=new ProcessBuilder(args).directory(file.getParent().toFile())
                .redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        // 清空全部继承项，也移除 JVM 选项注入、代理、数据库和模型服务环境变量。
        builder.environment().clear();
        try {
            var child=builder.start();
            try {
                if (!child.waitFor(SECONDS,TimeUnit.SECONDS)) return failed("超过分析时限 "+SECONDS+" 秒");
                if (child.exitValue()!=0) return failed("分析子进程异常退出");
                if (Files.size(output)>OUTPUT_BYTES) return failed("统计输出超过预算");
                return HistoryDatabase.JSON.readTree(output.toFile());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException("分析任务中断",interrupted);
            } finally {
                if (child.isAlive()) child.destroyForcibly().onExit().join();
            }
        } finally {
            Files.deleteIfExists(output);
        }
    }

    /** DuckDB 默认允许外部文件；精确例外先于关闭总开关设定，随后验证实际连接配置。 */
    static Connection restricted(Path file) throws SQLException,IOException {
        file=file.toRealPath();
        var settings=new Properties();
        settings.setProperty("threads","1");
        settings.setProperty("memory_limit",MEMORY);
        settings.setProperty("temp_directory","");
        settings.setProperty("preserve_insertion_order","true");
        settings.setProperty("autoinstall_known_extensions","false");
        settings.setProperty("autoload_known_extensions","false");
        settings.setProperty("allow_unsigned_extensions","false");
        var db=DriverManager.getConnection("jdbc:duckdb:",settings);
        try (var sql=db.createStatement()) {
            sql.execute("SET allowed_paths = ["+literal(file.toString())+"]");
            sql.execute("SET enable_external_access = false");
            sql.execute("SET lock_configuration = true");
            try (var values=sql.executeQuery("""
                    SELECT current_setting('enable_external_access'), current_setting('autoinstall_known_extensions'),
                           current_setting('autoload_known_extensions'), current_setting('allow_unsigned_extensions'),
                           current_setting('lock_configuration'), current_setting('threads'),
                           current_setting('temp_directory'), current_setting('allowed_paths')::VARCHAR,
                           current_setting('preserve_insertion_order'), current_setting('memory_limit')
                    """)) {
                if (!values.next() || values.getBoolean(1) || values.getBoolean(2) || values.getBoolean(3)
                        || values.getBoolean(4) || !values.getBoolean(5) || values.getInt(6)!=1
                        || !values.getString(7).isEmpty() || !values.getString(8).equals("["+file+"]") || !values.getBoolean(9)
                        || !values.getString(10).equals("256.0 MiB"))
                    throw new SQLException("DuckDB 设置未生效");
            }
            return db;
        } catch (SQLException | RuntimeException failure) {
            db.close();
            throw failure;
        }
    }

    /** @param limit 包含在统计中的最多行数 @return 带统计口径和解析证据的报告 */
    static ObjectNode profile(Path file,String format,int limit) throws IOException,SQLException {
        if (limit<1 || limit>ROWS || Files.size(file)>DataFiles.MAX_BYTES) throw new DataProblem("输入预算无效");
        file=file.toRealPath();
        String name=literal(file.toString());
        String reader=switch (format) {
            case "csv" -> "read_csv("+name+", delim=',', header=true, quote='\"', escape='\"', "
                    +"strict_mode=true, ignore_errors=false, allow_quoted_nulls=false, sample_size=-1, "
                    +"max_line_size=1048576, compression='none', parallel=false)";
            case "json","jsonl" -> "read_json("+name+", format='"+(format.equals("json")?"array":"newline_delimited")
                    +"', records=true, ignore_errors=false, sample_size=-1, maximum_object_size=1048576, "
                    +"maximum_depth=32, map_inference_threshold=-1, field_appearance_threshold=0, compression='none')";
            case "parquet" -> "read_parquet("+name+")";
            default -> throw new DataProblem("不支持的数据格式");
        };
        try (var db=restricted(file); var sql=db.createStatement()) {
            var columns=new ArrayList<Column>();
            try (var schema=sql.executeQuery("DESCRIBE SELECT * FROM "+reader)) {
                while (schema.next()) {
                    if (columns.size()>=COLUMNS || schema.getString(1).length()>256 || schema.getString(2).length()>4096)
                        throw new DataProblem("字段数量、名称或嵌套类型超出预算");
                    columns.add(new Column(schema.getString(1),schema.getString(2)));
                }
            }
            if (columns.isEmpty()) throw new DataProblem("没有可识别的表格列");
            sql.execute("CREATE TEMP TABLE prefix AS SELECT * FROM "+reader+" LIMIT "+(limit+1));
            long seen=scalar(sql,"SELECT count(*) FROM prefix");
            boolean limited=seen>limit;
            long rows=Math.min(seen,limit);
            sql.execute("CREATE TEMP VIEW sample AS SELECT * FROM prefix LIMIT "+limit);
            var result=base(limited?"limited":"complete");
            result.put("format",format).put("bytes",Files.size(file)).put("rows",rows)
                    .put("scope",limited?"顺序前缀":"完整文件").put("columnCount",columns.size())
                    .put("parseState","严格解析通过所需读取范围，拒绝跳过解析错误")
                    .put("duplicateRows",rows-scalar(sql,"SELECT count(*) FROM (SELECT DISTINCT * FROM sample)"));
            var fields=result.putArray("columns");
            for (var column:columns) fields.add(column.stats(sql,rows));
            var preview=result.putArray("preview");
            // 先在引擎端裁剪单元格，避免 JDBC 为少量预览复制超长文本。
            String projection=String.join(",",columns.stream().map(col -> "left("+col.sql()+"::VARCHAR,160)").toList());
            try (var values=sql.executeQuery("SELECT "+projection+" FROM sample LIMIT "+PREVIEW)) {
                while (values.next()) {
                    var row=preview.addArray();
                    for (int i=1;i<=columns.size();i++) row.add(values.getString(i));
                }
            }
            return result;
        }
    }

    /** 单列统计按 DuckDB 实际类型选取口径；SQL 标识符始终双引号转义。 */
    private record Column(String name,String type) {
        String sql() { return "\""+name.replace("\"","\"\"")+"\""; }

        /** 扫描同一份样本。分组只输出前十，但不同值和频数以完整已分析范围计算。 */
        ObjectNode stats(Statement statement,long rows) throws SQLException {
            String field=sql();
            var result=HistoryDatabase.JSON.createObjectNode().put("name",name).put("type",type)
                    .put("researchFieldHint",SE_NAMES.contains(name.toLowerCase(Locale.ROOT)));
            long missing=rows-scalar(statement,"SELECT count("+field+") FROM sample");
            result.put("nulls",missing);
            ratio(result,"nullRatio",missing,rows);
            boolean nested=type.startsWith("STRUCT(")||type.startsWith("MAP(")||type.startsWith("UNION(")||type.endsWith("]");
            // LIST 的聚合只展开长度，不读取元素明细。分组统计仅给出频数分布，不显示标识值。
            if (type.endsWith("[]")) {
                lengthStats(statement,"length("+field+")",result);
                return result.put("statistics","LIST 长度统计；嵌套元素内容未计算");
            }
            if (nested) return result.put("statistics","不适用：保留嵌套结构");
            if (type.equals("JSON")) {
                result.put("statistics","保留 JSON 原生类型分布");
                var counts=result.putObject("observedTypes");
                try (var r=statement.executeQuery("SELECT json_type("+field+"),count(*) FROM sample WHERE "
                        +field+" IS NOT NULL GROUP BY 1 ORDER BY 1")) {
                    int types=0;
                    while (r.next() && types++<20) counts.put(r.getString(1),r.getLong(2));
                }
                result.put("mixedTypes",counts.size()>1);
                return result;
            }
            boolean numeric=type.matches("(U?(TINY|SMALL|BIG|HUGE)?INT(EGER)?|FLOAT|DOUBLE|DECIMAL\\(.*\\))");
            boolean string=type.equals("VARCHAR");
            result.put("distinct",scalar(statement,"SELECT count(DISTINCT "+field+") FROM sample"));
            if ((string || numeric) && name.toLowerCase(Locale.ROOT).matches("(task|group|project|repository|repo|run|session)(_?id)"))
                groupSizes(statement,field,result);
            if (numeric) {
                // 最值保留原解析精度。转换为双精度后只汇总有限数，分位数使用线性插值。
                String input=field+"::DOUBLE";
                var metrics=result.putObject("numeric");
                try (var r=statement.executeQuery("SELECT min("+field+")::VARCHAR,max("+field+")::VARCHAR,avg("
                        +input+"),median("+input+"),stddev_pop("+input+"),quantile_cont("+input+",0.25),"
                        +"quantile_cont("+input+",0.75),count(*) FROM sample WHERE isfinite("+input+")")) {
                    r.next();
                    metrics.put("min",r.getString(1)).put("max",r.getString(2)).put("finite",r.getLong(8))
                            .put("nonFinite",rows-missing-r.getLong(8));
                    String[] names={"mean","median","populationStddev","q25","q75"};
                    for (int i=0;i<names.length;i++) {
                        double value=r.getDouble(i+3);
                        if (r.wasNull() || !Double.isFinite(value)) metrics.putNull(names[i]);
                        else metrics.put(names[i],value);
                    }
                }
            }
            if (string) {
                var lengths=result.putObject("text");
                try (var r=statement.executeQuery("SELECT count(*) FILTER(WHERE "+field+"=''),min(length("+field
                        +")),max(length("+field+")),avg(length("+field+")),median(length("+field+")) FROM sample")) {
                    r.next();
                    for (int i=1;i<=5;i++) {
                        String label=List.of("empty","minLength","maxLength","meanLength","medianLength").get(i-1);
                        if (r.getObject(i)==null) lengths.putNull(label);
                        else if (i<=3) lengths.put(label,r.getLong(i));
                        else lengths.put(label,r.getDouble(i));
                    }
                }
            }
            if (string || type.equals("BOOLEAN") || type.startsWith("ENUM")) {
                var top=result.putArray("top");
                try (var r=statement.executeQuery("SELECT left("+field+"::VARCHAR,160),count(*),length("+field
                        +"::VARCHAR)>160 FROM sample WHERE "+field+" IS NOT NULL GROUP BY "+field
                        +" ORDER BY 2 DESC,"+field+" ASC LIMIT "+TOP)) {
                    long covered=0;
                    while (r.next()) {
                        long count=r.getLong(2);
                        covered+=count;
                        var item=top.addObject().put("value",r.getString(1)).put("count",count).put("truncated",r.getBoolean(3));
                        ratio(item,"ratio",count,rows-missing);
                    }
                    result.put("outsideTop",rows-missing-covered);
                }
            }
            return result;
        }
    }

    /** 汇总同一统计范围的列表长度。全空列的长度界限保留 null，空列表记为长度零。 */
    private static void lengthStats(Statement sql,String size,ObjectNode result) throws SQLException {
        var summary=result.putObject("list");
        try (var r=sql.executeQuery("SELECT coalesce(sum("+size+"),0), count(*) FILTER(WHERE "+size+"=0),"
                +"min("+size+"),max("+size+") FROM sample")) {
            r.next();
            summary.put("elements",r.getLong(1)).put("empty",r.getLong(2));
            for (int i=3;i<=4;i++) {
                String key=i==3?"minLength":"maxLength";
                if (r.getObject(i)==null) summary.putNull(key);
                else summary.put(key,r.getLong(i));
            }
        }
        var counts=summary.putObject("lengthCounts");
        try (var r=sql.executeQuery("SELECT least("+size+",65),count("+size+") FROM sample WHERE "+size
                +" IS NOT NULL GROUP BY 1 ORDER BY 1")) {
            while (r.next()) counts.put(r.getInt(1)==65?"65+":r.getString(1),r.getLong(2));
        }
    }

    /** 分组规模分布涵盖全部已读行。供本机复核的逐组记录受展示预算限制。 */
    private static void groupSizes(Statement sql,String field,ObjectNode result) throws SQLException {
        var summary=result.putObject("groupSizeCounts");
        String groups=" FROM sample WHERE "+field+" IS NOT NULL GROUP BY "+field;
        long distinct=0;
        try (var r=sql.executeQuery("SELECT least(n,65),count(*) FROM (SELECT count(*) n"+groups+") GROUP BY 1 ORDER BY 1")) {
            while (r.next()) {
                long count=r.getLong(2);
                distinct+=count;
                summary.put(r.getInt(1)==65?"65+":r.getString(1),count);
            }
        }
        // 逐组值属于本机 EDA 原始研究数据，ResearchEvidence 的白名单不包含这一数组。
        int groupLimit=100;
        var entries=result.putArray("localGroupRecords");
        try (var r=sql.executeQuery("SELECT left("+field+"::VARCHAR,160),count(*),length("+field+"::VARCHAR)>160"
                +groups+" ORDER BY 2 DESC,"+field+" ASC LIMIT "+groupLimit)) {
            while (r.next()) entries.addObject().put("value",r.getString(1)).put("rows",r.getLong(2)).put("truncated",r.getBoolean(3));
        }
        result.put("groupsOutsideLocalDetail",distinct-entries.size());
    }

    /** 分母为零时明确记录不适用；类别比例的分母为非空行。 */
    private static void ratio(ObjectNode target,String name,long numerator,long denominator) {
        if (denominator==0) target.putNull(name);
        else target.put(name,(double)numerator/denominator);
    }

    /** SQL 路径字面量和标识符使用不同的转义规则。 */
    private static String literal(String value) { return "'"+value.replace("'","''")+"'"; }

    private static long scalar(Statement sql,String query) throws SQLException {
        try (var result=sql.executeQuery(query)) { result.next(); return result.getLong(1); }
    }

    /** 失败同样记录版本与执行边界，便于以后按相同口径复查。 */
    static ObjectNode failed(String message) { return base("failed").put("error",message); }

    private static ObjectNode base(String status) {
        var result=HistoryDatabase.JSON.createObjectNode().put("status",status).put("analyzer",DRIVER).put("reportVersion",2);
        result.putObject("configuration").put("maxRows",ROWS).put("maxColumns",COLUMNS).put("previewRows",PREVIEW)
                .put("topValues",TOP).put("timeoutSeconds",SECONDS).put("duckMemory",MEMORY).put("threads",1)
                .put("javaHeap","128 MiB").put("spill","disabled").put("maxOutputBytes",OUTPUT_BYTES);
        result.put("method","按文件读取顺序；计数、分组与去重按已分析范围精确计算；数值以双精度计算均值、总体标准差及线性插值分位数；不适用的统计不输出");
        return result;
    }

    /** 仅携带预定义、可直接展示的诊断。 */
    private static final class DataProblem extends IOException {
        @Serial private static final long serialVersionUID=1L;
        DataProblem(String message) { super(message); }
    }
}
