/*
 * 扫描配置模块：在首次请求前读取词表，把配置来源和可复用的筛选条件一起交给扫描命令。
 */
package researchradar;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import researchradar.filter.DatasetFilter;

/**
 * 一次扫描使用的配置快照。文件读取集中在这里，筛选器负责关键词本身的比较规则。
 * @param source 报告中可辨认的配置位置
 * @param bundled 本次是否实际选用内置资源，供 Web 在隐藏路径时展示
 * @param filter 已按首次拼写和顺序固定的关键词条件，供平台查询和本地匹配共享
 */
record KeywordConfig(String source, boolean bundled, DatasetFilter filter) {
    /** 开发时在 src/main/resources 下，打包后位于 JAR 内的同一相对位置。 */
    private static final String RESOURCE = "researchradar/keywords.txt";

    /**
     * 优先打开用户文件。只有能确认路径不存在时才选内置资源，坏链接和读取错误都会中止扫描。
     * @param override 工作目录下的覆盖文件，测试可传入临时路径
     * @return 本次实际使用的来源和筛选器
     * @throws IOException 无法读取所选文件、UTF-8 无效或没有有效关键词
     */
    static KeywordConfig load(Path override) throws IOException {
        return load(override, RESOURCE);
    }

    /** 按业务选择内置词表，文件优先级和严格 UTF-8 校验保持一致。 */
    static KeywordConfig load(Path override, String resource) throws IOException {
        // NOFOLLOW_LINKS 将悬空的最终链接视为已配置。权限不足、无法确认存在性时也尝试用户路径。
        boolean bundled = Files.notExists(override, LinkOption.NOFOLLOW_LINKS);
        String source = bundled ? "内置资源 classpath:" + resource : "自定义文件 " + override;
        try {
            if (!bundled && !Files.isRegularFile(override)) {
                throw new IOException("需要可读取的普通文件");
            }
            // ClassLoader 直接打开类路径中的条目，可以从已打包的 JAR 读取，无需解压文件。
            try (InputStream input = bundled ? KeywordConfig.class.getClassLoader().getResourceAsStream(resource)
                    : Files.newInputStream(override)) {
                if (input == null) {
                    throw new IOException("类路径中缺少默认词表");
                }
                return new KeywordConfig(source, bundled, readFilter(input));
            }
        } catch (IOException failure) {
            throw new IOException("关键词配置读取失败（" + source + "）：" + failure.getMessage(), failure);
        }
    }

    /**
     * 按 UTF-8 严格解码，识别可选的文件头 BOM、空行及整行注释。行内符号保留为关键词正文。
     * @param input 由调用者负责关闭的字节流
     * @return 以有效行创建的筛选器
     * @throws IOException 解码、读取失败或词表为空
     */
    private static DatasetFilter readFilter(InputStream input) throws IOException {
        var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8.newDecoder()));
        List<String> phrases = new ArrayList<>();
        String line = reader.readLine();
        if (line != null && line.startsWith("\uFEFF")) {
            line = line.substring(1);
        }
        while (line != null) {
            String phrase = line.strip();
            if (!phrase.isEmpty() && !phrase.startsWith("#")) {
                phrases.add(phrase);
            }
            line = reader.readLine();
        }
        if (phrases.isEmpty()) {
            throw new IOException("没有有效关键词");
        }
        return DatasetFilter.forKeywords(phrases);
    }
}
