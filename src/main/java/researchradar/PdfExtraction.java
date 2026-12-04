/* PDFBox 子进程入口。Web 父进程只接收有界 JSON，所有页面来自同一次严格打开的本地 PDF。 */
package researchradar;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.util.Version;

/** 将物理页码映射到原始文本流顺序。即使整页无文字，列表中也保留该位置。 */
public final class PdfExtraction {
    /** 文本字符串按 Unicode 码点计数；空白页仍保存提取器给出的原文。 */
    record Result(String state, String parser, Integer pages, List<String> texts) {}
    private PdfExtraction() {}

    /** 严格解析代替默认宽容修复，拒绝截断、伪造或结构异常的文档。 */
    static Result extract(Path file) throws IOException {
        String parser = "Apache PDFBox " + Version.getVersion();
        try (var source = new RandomAccessReadBufferedFile(file.toFile());
             var document = new PDFParser(source).parse(false)) {
            if (document.isEncrypted()) return new Result("已加密",parser,null,List.of());
            int pages = document.getNumberOfPages();
            if (pages == 0) throw new IOException("PDF 无物理页");
            if (pages > 200) return new Result("页数超限",parser,pages,List.of());
            var texts = new ArrayList<String>();
            int chars = 0, empty = 0;
            var reader = new PDFTextStripper();
            reader.setLineSeparator("\n");
            for (int page = 1; page <= pages; page++) {
                reader.setStartPage(page);
                reader.setEndPage(page);
                String text = reader.getText(document);
                if (text.indexOf(0) >= 0) return new Result("含数据库无法保存的空字符",parser,pages,List.of());
                chars = Math.addExact(chars,text.codePointCount(0,text.length()));
                if (chars > 2_000_000) return new Result("文本超限",parser,pages,List.of());
                if (text.isBlank()) empty++;
                texts.add(text);
            }
            String state = empty == pages ? "无可提取文字" : empty > 0 ? "部分页面无文字" : "正文可用";
            return new Result(state,parser,pages,List.copyOf(texts));
        } catch (InvalidPasswordException encrypted) {
            return new Result("已加密",parser,null,List.of());
        }
    }

    /** 子进程唯一入口，只接受父进程创建的两个私有路径。失败退出不会交付半份 JSON。 */
    public static void main(String[] args) throws IOException {
        var result = extract(Path.of(args[0]));
        HistoryDatabase.JSON.writeValue(Path.of(args[1]).toFile(),result);
    }

    /** 将 PDFBox 放入 256 MiB 堆的单独 JVM，解析超时、取消或异常都等待进程退出后清理输出。 */
    static Result isolated(Path pdf, Path output) throws IOException {
        String main = PdfExtraction.class.getName();
        var args = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-Xmx256m","-XX:+ExitOnOutOfMemoryError","-cp",System.getProperty("java.class.path")));
        // Spring Boot 的嵌套依赖由同一 Web JAR 的加载器展开。开发和测试使用普通类路径。
        if (PdfExtraction.class.getClassLoader().getClass().getName().startsWith("org.springframework.boot.loader.")) {
            args.add("-Dloader.main=" + main);
            main = "org.springframework.boot.loader.launch.PropertiesLauncher";
        }
        args.addAll(List.of(main,pdf.toAbsolutePath().toString(),output.toAbsolutePath().toString()));
        var builder = new ProcessBuilder(args).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        // PDF 解析子进程只读本机文件，不需要继承后端模型服务的密钥。
        builder.environment().remove(ProviderId.OPENAI.variable);
        builder.environment().remove(ProviderId.DEEPSEEK.variable);
        builder.environment().remove(ProviderId.VLLM.variable);
        var process=builder.start();
        try {
            if (!process.waitFor(60,TimeUnit.SECONDS)) throw new IOException("PDF 解析超过 60 秒");
            if (process.exitValue() != 0) throw new IOException("PDF 结构损坏或解析器异常退出");
            if (Files.size(output) > 16L*1024*1024) throw new IOException("PDF 解析输出超限");
            return HistoryDatabase.JSON.readValue(output.toFile(),Result.class);
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            throw new IOException("PDF 解析已中断",stop);
        } finally {
            if (process.isAlive()) process.destroyForcibly().onExit().join();
        }
    }
}
