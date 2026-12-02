/*
 * 配置测试：在临时工作目录创建或省略词表，核对实际来源、UTF-8 读取和保序去重结果。
 */
package researchradar;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 直接检验文件到扫描条件的转换，无需访问网络或历史文件。 */
class KeywordConfigTest {
    /** 每个用例从空目录开始，项目中的 config/keywords.txt 对结果没有影响。 */
    @TempDir
    Path directory;

    /** 未建立 config 目录时，从类路径读到发布版的 18 个初始词，并核对首次拼写和顺序。
     * @throws IOException 默认资源缺失或解码失败 */
    @Test
    void loadsPackagedDefaultsWhenOverrideIsAbsent() throws IOException {
        Path override = directory.resolve("config/keywords.txt");
        KeywordConfig config = KeywordConfig.load(override);
        assertEquals("内置资源 classpath:researchradar/keywords.txt", config.source());
        assertEquals(List.of("software engineering", "mining software repositories", "coding agent",
                "agentic workflow", "LLM for software engineering", "code generation", "GitHub Actions",
                "continuous integration", "technical debt", "self-admitted technical debt", "software testing",
                "test generation", "bug report", "program repair", "code review", "software evolution",
                "requirements engineering", "developer-LLM interaction"), config.filter().keywords());
        assertFalse(Files.exists(override.getParent()));
    }

    /** 用带 BOM、CRLF、整行注释、全角空格和大小写重复的 UTF-8 文本完全覆盖内置词表。
     * @throws IOException 准备配置或读取失败 */
    @Test
    void overrideKeepsFirstSpellingOrderAndInlinePunctuation() throws IOException {
        Path override = directory.resolve("keywords.txt");
        Files.writeString(override, "\uFEFF　GitHub Actions \r\n  # 注释\r\n\t\r\n"
                + "  需求　工程 \r\ngithub ACTIONS\r\n C# \r\n需求　工程\r\n", StandardCharsets.UTF_8);
        KeywordConfig config = KeywordConfig.load(override);
        assertEquals("自定义文件 " + override, config.source());
        assertEquals(List.of("GitHub Actions", "需求　工程", "C#"), config.filter().keywords());
    }
}
