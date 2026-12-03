/* 全文缓存边界。只从数据库校验过的版本生成地址，临时文件和发布文件位于同一个私有目录。 */
package researchradar;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.*;

/** 文件名按版本身份摘要生成。每次复用前核验文件内容，发布采用拒绝覆盖的硬链接。 */
final class PdfCache {
    /** 文件锁竞争立即返回。单篇网络操作从取得许可前计时，包含三秒限速等待。 */
    private static final Duration NETWORK_LIMIT = Duration.ofSeconds(65);
    /** 最大单篇字节数。long 能直接与 HTTP 长度和磁盘文件大小比较。 */
    static final long MAX_BYTES = 50L * 1024 * 1024;
    /** 文件名只在这个固定根目录内解释。 */
    final Path directory;
    /** 程序化下载的固定根地址，和浏览器使用的核对地址分别保存。 */
    private final URI endpoint;
    /** 与元数据扫描共用的用户级锁。 */
    private final Path lock;
    /** 传入缩短的等待上限可在回环服务中验证慢正文。 */
    private final Duration timeout;
    /** 每次实际接收并允许缓存的字节数。 */
    private final long limit;

    /** 生产端点固定。本类没有从 HTTP 参数覆盖根地址或目录的接口。 */
    PdfCache() {
        this(Path.of("data","papers"), URI.create("https://export.arxiv.org/pdf/"),
                ArxivAccess.DEFAULT_LOCK, Duration.ofSeconds(60), MAX_BYTES);
    }

    /** 测试用构造器以回环服务、临时目录和较小预算复现传输故障。 */
    PdfCache(Path directory, URI endpoint, Path lock, Duration timeout, long limit) {
        this.directory = directory;
        this.endpoint = endpoint;
        this.lock = lock;
        this.timeout = timeout;
        this.limit = limit;
    }

    /** @param paper 从指定版本行读回的元数据
     * @return 由平台根地址与已证明的身份生成的唯一请求目标
     * @throws IOException 原始链接缺失、非官方或与版本不符 */
    URI target(ArxivPaper paper) throws IOException {
        if (paper.verifiedPdfUrl() == null) throw new IOException("论文没有可信的版本 PDF");
        return endpoint.resolve(paper.baseId() + "v" + paper.version());
    }

    /** 旧式编号中的斜线只参与散列，不成为文件系统路径。 */
    Path file(ArxivPaper paper) {
        byte[] key = (paper.baseId() + "v" + paper.version()).getBytes(StandardCharsets.UTF_8);
        return directory.resolve(HexFormat.of().formatHex(digest().digest(key)) + ".pdf");
    }

    /** 创建仅所有者可进入的目录，拒绝通过符号链接写到其他位置。 */
    Path temporary(String suffix) throws IOException {
        var parent = directory.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        if (Files.isSymbolicLink(parent))
            throw new IOException("缓存父目录含符号链接");
        try { Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))); }
        catch (FileAlreadyExistsException exists) {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("缓存目录异常");
        }
        var privateMode = PosixFilePermissions.fromString("rwx------");
        if (!privateMode.containsAll(Files.getPosixFilePermissions(directory,LinkOption.NOFOLLOW_LINKS)))
            throw new IOException("缓存目录需要仅当前用户可访问");
        return Files.createTempFile(directory, ".processing-", suffix);
    }

    /** 消息摘要实例不能在线程间共享；Java 标准实现必须提供 SHA-256。 */
    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    /** 以与下载相同的上限核对已有文件，避免一次性把整个 PDF 读进堆中。
     * @param file 私有目录内的发布文件或本任务创建的临时文件
     * @return 小写十六进制 SHA-256
     * @throws IOException 无法读取普通文件或实际大小超限 */
    String hash(Path file) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > limit)
            throw new IOException("缓存文件缺失或大小异常");
        var digest = digest();
        try (var input = new java.security.DigestInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS), digest)) {
            byte[] buffer = new byte[16384];
            long count = 0;
            for (int n; (n = input.read(buffer)) != -1;) {
                count += n;
                if (count > limit) throw new IOException("缓存文件超限");
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** 锁中完成等待与整个响应，403、429 和重定向直接报告。
     * @param paper 已验证版本元数据 @param temp 本任务创建的同目录临时文件
     * @throws IOException 访问锁、时限、状态、媒体类型、大小或文件边界检查失败 */
    void download(ArxivPaper paper, Path temp) throws IOException {
        URI uri = target(paper);
        var budget = new RequestBudget(NETWORK_LIMIT,System::nanoTime,java.time.Clock.systemUTC(),Thread::sleep,System.err);
        ArxivAccess.locked(lock, () -> {
            ArxivAccess.awaitInterval(budget);
            Duration left = budget.remaining();
            receive(uri, temp, timeout.compareTo(left) < 0 ? timeout : left);
            return null;
        });
    }

    /** 完整预算从发送前开始，正文超时通过关闭流唤醒阻塞的 read。 */
    private void receive(URI uri, Path temp, Duration responseLimit) throws IOException {
        var request = HttpRequest.newBuilder(uri).timeout(responseLimit).header("Accept","application/pdf")
                .header("User-Agent", MetadataHttpClient.USER_AGENT).GET().build();
        long start = System.nanoTime();
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER).build()) {
            var response = client.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try (var input = response.body()) {
                if (response.statusCode() != 200) {
                    var retry = response.headers().firstValue("Retry-After").orElse("");
                    ArxivAccess.defer(lock, retry);
                    throw new IOException("PDF HTTP " + response.statusCode() + (retry.isEmpty() ? "" : "，Retry-After " + retry));
                }
                String type = response.headers().firstValue("Content-Type").orElse("").split(";",2)[0].strip();
                if (!type.equalsIgnoreCase("application/pdf")) throw new IOException("PDF 响应媒体类型错误");
                long length = response.headers().firstValueAsLong("Content-Length").orElse(-1);
                if (length > limit) throw new IOException("PDF 超过字节上限");
                try (var timer = Executors.newSingleThreadScheduledExecutor()) {
                    var alarm = timer.schedule(() -> closeOnTimeout(input),
                            responseLimit.toNanos() - (System.nanoTime()-start), TimeUnit.NANOSECONDS);
                    try { copy(input,temp,length); }
                    catch (IOException failure) {
                        if (System.nanoTime()-start >= responseLimit.toNanos()) throw new IOException("PDF 完整响应超时",failure);
                        throw failure;
                    } finally { alarm.cancel(false); }
                }
                if (System.nanoTime()-start >= responseLimit.toNanos()) throw new IOException("PDF 完整响应超时");
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            throw new IOException("PDF 下载已中断",stop);
        }
    }

    /** 定时器从另一线程关闭响应流，使阻塞的读取立即返回。 */
    private static void closeOnTimeout(InputStream input) {
        try { input.close(); } catch (IOException ignored) { /* 接收线程负责报告正文错误。 */ }
    }

    /** 按实际字节逐块检查上限，再验证声明长度、文件头和末尾 EOF 标记。严格结构检查在解析子进程执行。 */
    private void copy(InputStream input, Path temp, long expected) throws IOException {
        long count = 0;
        byte[] buffer = new byte[16384];
        try (var out = Files.newOutputStream(temp)) {
            for (int n; (n=input.read(buffer)) != -1;) {
                count += n;
                if (count > limit) throw new IOException("PDF 超过字节上限");
                out.write(buffer,0,n);
            }
        }
        if (expected >= 0 && count != expected) throw new IOException("PDF 响应正文中断");
        try (var file = new java.io.RandomAccessFile(temp.toFile(),"r")) {
            byte[] header = new byte[5];
            file.readFully(header);
            file.seek(Math.max(0,count-1024));
            byte[] tail = new byte[(int)(count-file.getFilePointer())];
            file.readFully(tail);
            if (!new String(header,StandardCharsets.US_ASCII).equals("%PDF-") ||
                    !new String(tail,StandardCharsets.ISO_8859_1).stripTrailing().endsWith("%%EOF"))
                throw new IOException("文件不是完整 PDF");
        }
    }
}
