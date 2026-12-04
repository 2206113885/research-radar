/* 私有数据文件缓存。只从固定导入目录或清单指定的官方对象复制字节。 */
package researchradar;

import java.io.*;
import java.nio.channels.Channels;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;
import java.util.stream.Stream;

/** 缓存以 SHA-256 寻址。分析前重验并复制一份，解析器不接触原始导入目录。 */
final class DataFiles {
    static final long MAX_BYTES=100L*1024*1024;
    static final String IMPORT_DIRECTORY="private/datasets/import";
    private final Path root;

    /** @param root 启动目录下的专用根；作为测试依赖时可使用独立临时目录 */
    DataFiles(Path root) { this.root=root.toAbsolutePath().normalize(); }

    /** 注册信息只暴露文件标识。手工绑定版本时同时给出哈希证据的实际强度。 */
    record Stored(String name,String format,long bytes,String sha256,String acquisition,String revision,
                  String original,String verification,String license,String platform,String officialUri) {}
    record ImportChoice(String name,long bytes) {}
    private record Hashes(long bytes,String sha256,String git,String md5) {}

    /** 读取可导入的平级常规文件，工作台不提供浏览其他目录的能力。 */
    List<ImportChoice> choices() throws IOException {
        if (Files.notExists(root,LinkOption.NOFOLLOW_LINKS)) return List.of();
        requireParent();
        Path base=secureDirectory(root,false);
        if (base==null) return List.of();
        Path imports=secureDirectory(base.resolve("import"),false);
        if (imports==null) return List.of();
        try (var entries=Files.list(imports)) {
            var choices=new ArrayList<ImportChoice>();
            for (var file:entries.limit(1000).toList()) {
                String name=file.getFileName().toString();
                if (safeName(name) && format(name)!=null && Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)
                        && singleLink(file)) choices.add(new ImportChoice(name,Files.size(file)));
            }
            return choices.stream().sorted(Comparator.comparing(ImportChoice::name)).toList();
        }
    }

    /** @param entry 可选的历史清单条目 @return 私有缓存及手工声明的匹配结果 */
    Stored acquire(DataPlatforms platform,DataPlatforms.Manifest manifest,DataPlatforms.FileEntry entry,String local)
            throws IOException {
        String name=local==null?entry.path():local;
        String type=format(name);
        if (type==null) throw new FileIssue("文件格式须为 CSV、JSONL、JSON 或 Parquet");
        Path base=prepare();
        Path temp=Files.createTempFile(base,"incoming-",".tmp",permissions("rw-------"));
        try {
            String officialUri="";
            if (local==null) {
                officialUri=platform.download(manifest,entry,temp);
            } else {
                if (!safeName(local)) throw new FileIssue("导入文件名无效");
                Path source=base.resolve("import").resolve(local);
                requireRegular(source);
                if (Files.size(source)>MAX_BYTES) throw new FileIssue("文件超出 100 MiB");
                try (var input=Channels.newInputStream(Files.newByteChannel(source,
                        Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)));
                     var output=Files.newOutputStream(temp)) {
                    copy(input,output);
                }
            }
            var hashes=hashes(temp);
            String verified=verification(entry,hashes,temp,local==null);
            if (type.equals("parquet")) checkParquet(temp);
            Path cache=base.resolve("cache").resolve(hashes.sha256());
            if (Files.exists(cache,LinkOption.NOFOLLOW_LINKS)) {
                requireRegular(cache);
                if (!hashes(cache).sha256().equals(hashes.sha256())) throw new FileIssue("本机缓存哈希冲突");
            } else {
                Files.move(temp,cache,StandardCopyOption.ATOMIC_MOVE);
            }
            return new Stored(name,type,hashes.bytes(),hashes.sha256(),local==null?"official":"manual",
                    manifest==null?"":manifest.revision(),entry==null?name:entry.path(),verified,
                    manifest==null?"":manifest.license(),manifest==null?"":manifest.target().platform(),officialUri);
        } finally { Files.deleteIfExists(temp); }
    }

    /** 每次运行都重验私有缓存。只有本任务的固定文件名进入 SQL。 */
    com.fasterxml.jackson.databind.JsonNode profile(Stored file) throws IOException {
        if (!file.sha256().matches("[0-9a-f]{64}") || !Set.of("csv","jsonl","json","parquet").contains(file.format()))
            throw new FileIssue("文件登记值无效");
        Path base=prepare();
        Path source=base.resolve("cache").resolve(file.sha256());
        requireRegular(source);
        Path task=Files.createTempDirectory(base,"profile-",permissions("rwx------"));
        try {
            Path target=Files.createFile(task.resolve("input."+file.format()),permissions("rw-------"));
            try (var in=Channels.newInputStream(Files.newByteChannel(source,
                    Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)));
                 var out=Files.newOutputStream(target)) { copy(in,out); }
            var verified=hashes(target);
            if (!verified.sha256().equals(file.sha256()) || verified.bytes()!=file.bytes())
                throw new FileIssue("分析输入与登记 SHA-256 不一致");
            return DuckDataProfile.isolated(target,file.format());
        } finally {
            try (Stream<Path> children=Files.walk(task)) {
                for (Path path:children.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    /** 目录从固定入口开始逐级初始化，不跟随外部链接。缓存和工作区使用仅属主访问的权限。 */
    private Path prepare() throws IOException {
        Path parent=root.getParent();
        if (!Files.exists(parent,LinkOption.NOFOLLOW_LINKS)) secureDirectory(parent,true);
        requireParent();
        Path base=secureDirectory(root,true).toRealPath();
        secureDirectory(base.resolve("import"),true);
        secureDirectory(base.resolve("cache"),true);
        return base;
    }

    private void requireParent() throws IOException {
        Path parent=root.getParent();
        if (!Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS))
            throw new FileIssue("私有数据父目录无效");
        var permissions=Files.getPosixFilePermissions(parent,LinkOption.NOFOLLOW_LINKS);
        if (permissions.stream().anyMatch(mode -> mode==java.nio.file.attribute.PosixFilePermission.GROUP_WRITE
                || mode==java.nio.file.attribute.PosixFilePermission.OTHERS_WRITE))
            throw new FileIssue("私有数据父目录不能由其他用户写入");
    }

    private static Path secureDirectory(Path path,boolean create) throws IOException {
        if (Files.notExists(path,LinkOption.NOFOLLOW_LINKS)) {
            if (!create) return null;
            try { Files.createDirectory(path,permissions("rwx------")); }
            catch (FileAlreadyExistsException concurrent) { /* 另一实例创建后仍执行同一权限检查。 */ }
        }
        if (!Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(path,LinkOption.NOFOLLOW_LINKS)
                        .equals(PosixFilePermissions.fromString("rwx------")))
            throw new FileIssue("数据目录须为非链接目录且权限为 0700");
        return path;
    }

    /** 文件名是一个完整路径分量。扩展名只决定解析器，永远不执行内容。 */
    static boolean safeName(String name) {
        return !name.isBlank() && name.length()<=240 && !name.startsWith(".") && name.indexOf('/')<0
                && name.indexOf('\\')<0 && name.codePoints().noneMatch(Character::isISOControl);
    }

    static String format(String name) {
        int dot=name.lastIndexOf('.');
        if (dot<0) return null;
        String result=name.substring(dot+1).toLowerCase(Locale.ROOT);
        return Set.of("csv","json","jsonl","parquet").contains(result)?result:null;
    }

    /** 分块拷贝用实际字节数限制输入；中断也会回到调用者的清理块。 */
    private static void copy(InputStream source,OutputStream target) throws IOException {
        var buffer=new byte[64*1024];
        long copied=0;
        for (int size;(size=source.read(buffer))!=-1;) {
            copied+=size;
            if (copied>MAX_BYTES || Thread.currentThread().isInterrupted()) throw new FileIssue("文件超出 100 MiB 或复制已中断");
            target.write(buffer,0,size);
        }
    }

    /** 计算本地 SHA-256、Git 对象 SHA-1 与 Zenodo 常见 MD5。后两者仅用于匹配平台标识。 */
    private static Hashes hashes(Path path) throws IOException {
        requireRegular(path);
        long size=Files.size(path);
        if (size>MAX_BYTES) throw new FileIssue("文件超出 100 MiB");
        var sha=digest("SHA-256");
        var git=digest("SHA-1");
        var md5=digest("MD5");
        git.update(("blob "+size+"\0").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        try (var input=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
            var buffer=new byte[64*1024];
            long read=0;
            for (int n;(n=input.read(buffer))!=-1;) {
                read+=n;
                if (read>size) throw new FileIssue("文件字节数发生变化");
                sha.update(buffer,0,n); git.update(buffer,0,n); md5.update(buffer,0,n);
            }
            if (read!=size) throw new FileIssue("文件字节数发生变化");
        }
        var hex=HexFormat.of();
        return new Hashes(size,hex.formatHex(sha.digest()),hex.formatHex(git.digest()),hex.formatHex(md5.digest()));
    }

    /** SHA-256 可核对内容；MD5 匹配只说明平台校验。LFS 指针不能被登记为实际数据。 */
    private static String verification(DataPlatforms.FileEntry entry,Hashes hashes,Path file,boolean official) throws IOException {
        try (var input=Files.newInputStream(file)) {
            var prefix=new String(input.readNBytes(80),java.nio.charset.StandardCharsets.US_ASCII);
            if (prefix.startsWith("version https://git-lfs.github.com/spec/v1"))
                throw new FileIssue("所选文件为 Git LFS 指针，请手工导入实际数据对象");
        }
        if (entry==null) return "未绑定平台文件，只有本地 SHA-256";
        if (entry.bytes()!=null && entry.bytes()!=hashes.bytes()) throw new FileIssue("实际字节数与清单不一致");
        String mark=entry.checksum();
        String computed=mark.startsWith("git-sha1:")?"git-sha1:"+hashes.git():
                mark.startsWith("sha256:")?"sha256:"+hashes.sha256():mark.startsWith("md5:")?"md5:"+hashes.md5():"";
        if (computed.isEmpty()) {
            if (official) throw new FileIssue("官方文件缺少可核对的校验值");
            return "手工声明与清单条目对应，平台校验不可用";
        }
        if (!mark.equalsIgnoreCase(computed)) throw new FileIssue("平台文件校验值不一致");
        return "平台校验通过（"+mark.substring(0,mark.indexOf(':'))+"）";
    }

    /** 只接受普通 Parquet 的首尾魔数，解析错误仍由 DuckDB 诊断。 */
    private static void checkParquet(Path path) throws IOException {
        try (var file=new RandomAccessFile(path.toFile(),"r")) {
            if (file.length()<12 || file.readInt()!=0x50415231) throw new FileIssue("Parquet 文件头无效");
            file.seek(file.length()-4);
            if (file.readInt()!=0x50415231) throw new FileIssue("Parquet 文件尾无效");
        }
    }

    private static boolean singleLink(Path file) throws IOException {
        return ((Number)Files.getAttribute(file,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).intValue()==1;
    }

    private static void requireRegular(Path file) throws IOException {
        if (!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS) || !singleLink(file))
            throw new FileIssue("需要普通文件，拒绝符号链接、硬链接及特殊文件");
    }

    /** 固定可公开的文件预算、路径与校验诊断，不含敏感路径。 */
    static final class FileIssue extends IOException {
        @Serial private static final long serialVersionUID=1L;
        FileIssue(String message) { super(message); }
    }

    static MessageDigest digest(String algorithm) {
        try { return MessageDigest.getInstance(algorithm); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static java.nio.file.attribute.FileAttribute<Set<java.nio.file.attribute.PosixFilePermission>> permissions(String mode) {
        return PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(mode));
    }
}
