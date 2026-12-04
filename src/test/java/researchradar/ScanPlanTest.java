/* 查询窗口与计划回归：固定时钟和本地词表覆盖原七天契约、平台参数和日历边界。 */
package researchradar;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 不访问平台。用同一计划核对五个实际 HTTP 参数构造器及精度。 */
class ScanPlanTest {
    /** UTC 当前时间包含亚毫秒部分，计划只核对到毫秒。 */
    private static final Instant NOW = Instant.parse("2026-12-04T10:11:12.123456Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    @TempDir Path directory;

    /** 旧入口及控制台的默认和三个预设均采用固定小时数。 */
    @Test void presetAndDefault() throws Exception {
        assertEquals(new ScanWindow(NOW), plan("ZENODO", "", "", "", "").window());
        for (int days : new int[]{1, 7, 30}) {
            var w = plan("ZENODO", Integer.toString(days), "", "", "").window();
            assertEquals(Duration.ofDays(days), Duration.between(w.start(), w.end()));
            assertEquals(Instant.parse("2026-12-04T10:11:12.123Z"), w.end());
            assertTrue(w.contains(w.start()));
            assertFalse(w.contains(w.end().plusMillis(1)));
        }
    }

    /** 闰年、跨月与时区转换的首尾均闭合，夏令时一天不等于固定 24 小时。 */
    @Test void datesAndDaylightSaving() throws Exception {
        var shanghai = plan("ZENODO", "", "2024-02-29", "2024-03-01", "Asia/Shanghai");
        assertEquals("Asia/Shanghai", shanghai.zone());
        assertEquals(Instant.parse("2024-02-28T16:00:00Z"), shanghai.window().start());
        assertEquals(Instant.parse("2024-03-01T15:59:59.999Z"), shanghai.window().end());
        var zone = ZoneId.of("America/New_York");
        var spring = LocalDate.of(2024, 3, 10);
        var autumn = LocalDate.of(2024, 11, 3);
        assertEquals(Duration.ofHours(23).minusMillis(1), span(ScanWindow.dates(spring, spring, zone)));
        assertEquals(Duration.ofHours(25).minusMillis(1), span(ScanWindow.dates(autumn, autumn, zone)));
        var skipped = LocalDate.of(2011, 12, 30);
        assertThrows(IllegalArgumentException.class, () -> ScanWindow.dates(skipped, skipped, ZoneId.of("Pacific/Apia")));
    }

    /** 自定义毫秒、未来、反向、错误时区和超过预算的区间均在采集前检查。 */
    @Test void validatesCustomRange() throws Exception {
        var start = "2026-10-01T12:00:00.321Z";
        var end = "2026-10-02T12:00:00.123Z";
        assertEquals(Instant.parse(start), plan("DATACITE", "", start, end, "").window().start());
        assertThrows(IllegalArgumentException.class, () -> plan("ZENODO", "", end, start, ""));
        assertThrows(IllegalArgumentException.class, () -> plan("ZENODO", "", start, "2026-12-05T00:00:00Z", ""));
        assertThrows(IllegalArgumentException.class, () -> plan("ZENODO", "", "2024-02-30", "2024-02-30", "UTC"));
        assertThrows(IllegalArgumentException.class, () -> plan("ZENODO", "", "2024-02-29", "2024-02-29", "invalid"));
        assertThrows(IllegalArgumentException.class, () -> plan("ZENODO", "", "2024-01-01", "2024-07-01", "UTC"));
        assertThrows(IllegalArgumentException.class, () -> plan("ZENODO", "7", start, end, ""));
        assertThrows(IllegalArgumentException.class, () -> plan("ZENODO,ZENODO", "", start, end, ""));
        assertThrows(IllegalArgumentException.class, () -> plan("", "", start, end, ""));
    }

    /** 五种预览参数保留各自时间语义、查询数量及已交付的页数。 */
    @Test void strategiesUseOfficialParameters() throws Exception {
        var range = plan("HUGGINGFACE,GITHUB,ARXIV,DATACITE,ZENODO", "",
                "2026-10-01T02:05:30.123Z", "2026-10-02T15:02:33.456Z", "");
        var s = range.sources();
        assertEquals(java.util.List.of("Zenodo", "DataCite", "arXiv", "GitHub", "Hugging Face"),
                s.stream().map(ScanPlan.Strategy::label).toList());
        assertEquals(java.util.List.of(10, 20, 12, 2, 2), s.stream().map(ScanPlan.Strategy::pagesPerQuery).toList());
        assertTrue(query(s.get(0),0).contains("created:[2026-10-01T02:05:30.123Z TO 2026-10-02T15:02:33.456Z]"));
        assertTrue(query(s.get(1),0).contains("resource-type-id=dataset&sort=-created&disable-facets=true"));
        assertTrue(query(s.get(2),0).contains("submittedDate:[202610010205 TO 202610021503]"));
        assertEquals(2, s.get(3).queries().size());
        assertTrue(query(s.get(3),0).contains("created:2026-10-01T02:05:30Z..2026-10-02T15:02:33Z"));
        assertTrue(query(s.get(3),1).contains("pushed:2026-10-01T02:05:30Z..2026-10-02T15:02:33Z"));
        assertTrue(query(s.get(4),0).contains("sort=lastModified"));
        assertFalse(query(s.get(4),0).contains("2026"));
        assertEquals(s.get(0).keywordFingerprint(), s.get(1).keywordFingerprint());
    }

    /** 同一词表文件改写后，先前已生成的预览仍保持原文和哈希。 */
    @Test void immutableKeywordSnapshot() throws Exception {
        var plan = plan("ZENODO", "1", "", "", "");
        Files.writeString(directory.resolve("words"), "new keyword");
        var newer = plan("ZENODO", "1", "", "", "");
        assertEquals(java.util.List.of("software engineering"), plan.sources().getFirst().keywords());
        assertNotEquals(plan.sources().getFirst().keywordFingerprint(), newer.sources().getFirst().keywordFingerprint());
    }

    /** 每次独立绑定临时配置，无生产路径或真实请求。 */
    private ScanPlan plan(String sources, String days, String start, String end, String zone) throws Exception {
        var words = directory.resolve("words");
        if (!Files.exists(words)) Files.writeString(words, "software engineering");
        var datasets = new SourcesScanCommand(new ZenodoSource(new ZenodoClient()), new DataCiteSource(new DataCiteClient()), words);
        var arxiv = new ArxivScan(ArxivScan.ENDPOINT, directory.resolve("lock"), words);
        var resources = new java.util.EnumMap<ResourceSource, ResourceScanner>(ResourceSource.class);
        for (var source : ResourceSource.values())
            resources.put(source, new ResourceScanner(source, source.endpoint, null, words, Duration.ZERO));
        return ScanPlan.prepare(sources, days, start, end, zone, CLOCK, datasets, arxiv, Map.copyOf(resources));
    }

    /** 测试以非媒体客户端解码实际参数。 */
    private static String query(ScanPlan.Strategy s, int index) {
        return URLDecoder.decode(s.queries().get(index), StandardCharsets.UTF_8);
    }

    /** 比较边界间的时长。 */
    private static Duration span(ScanWindow w) { return Duration.between(w.start(), w.end()); }
}
