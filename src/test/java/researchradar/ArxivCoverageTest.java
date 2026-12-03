/* 分页策略回归。用固定 Atom 页序列驱动正式的偏移计算、去重及覆盖证据。 */
package researchradar;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 不随索引变化的本地样本。真实 GET 和三秒重试间隔另由 ArxivScanTest 测量。 */
class ArxivCoverageTest {
    /** 所有生成记录都在已知 UTC 窗口内，默认使用相同软件工程短语。 */
    private final ArxivScan.Evidence evidence = new ArxivScan.Evidence(UUID.randomUUID(), DataCiteFixtures.WINDOW);

    /** 从已审核的 XML 构造总数、起点、条数和版本编号可控的页，再走实际 Atom 解析器。 */
    private static ArxivAtom.Page page(int start, int total, int firstId, int count) throws IOException {
        String sample = ArxivScanTest.xml();
        int first = sample.indexOf("<entry>"), end = sample.indexOf("</entry>") + "</entry>".length();
        var body = new StringBuilder(sample.substring(0, first)
                .replace(">1</o:totalResults>", ">" + total + "</o:totalResults>")
                .replace(">0</o:startIndex>", ">" + start + "</o:startIndex>"));
        for (int i = 0; i < count; i++) {
            body.append(sample.substring(first, end).replace("01234", String.format(Locale.ROOT, "%05d", firstId+i)));
        }
        return ArxivAtom.parse(body.append(sample.substring(end)).toString());
    }

    /** 统一走正式循环，入选结果和证据分别断言。 */
    private List<ArxivPaper> collect(ArxivScan.PageReader reader) throws IOException {
        return ArxivScan.collectPages(DataCiteFixtures.WINDOW, List.of("code review"), evidence, reader);
    }

    /** 固定 218 个位置需要八个满页和一个 18 条尾页，验证每次请求的 start。 */
    @Test void covers218Positions() throws Exception {
        var offsets = new ArrayList<Integer>();
        var papers = collect(start -> {
            offsets.add(start);
            return page(start,218,start,Math.min(25,218-start));
        });
        assertEquals(List.of(0,25,50,75,100,125,150,175,200), offsets);
        assertEquals(218,evidence.platformTotal);
        assertEquals(218,evidence.visitedPositions);
        assertEquals(218,evidence.distinctVersions);
        assertEquals(218,papers.size());
        assertEquals(218,evidence.selectedVersions);
        assertTrue(evidence.coverageComplete);
        assertEquals(0,evidence.remainingPositions);
    }

    /** 平台 318 条时只核对 300 个位置，明确报告仍有 18 个位置未访问。 */
    @Test void stopsAtTwelvePages() throws Exception {
        collect(start -> page(start,318,start,25));
        assertEquals(12,evidence.pages.size());
        assertEquals(300,evidence.visitedPositions);
        assertEquals(18,evidence.remainingPositions);
        assertFalse(evidence.coverageComplete);
        assertTrue(evidence.reason.contains("预算"));
    }

    /** 总数变化并伴随跨页重叠。位置数、原始入选次数、不同版本数要能分别核对。 */
    @Test void retainsDriftAndDuplicatesEvenAtBudget() throws Exception {
        collect(start -> page(start,start == 0 ? 400 : 399,Math.max(0,start-1),25));
        assertEquals(300,evidence.visitedPositions);
        assertEquals(300,evidence.matched);
        assertEquals(299,evidence.distinctVersions);
        assertEquals(299,evidence.selectedVersions);
        assertTrue(evidence.paginationDrift);
        assertNull(evidence.remainingPositions);
        assertFalse(evidence.coverageComplete);
        assertTrue(evidence.reason.contains("漂移"));
    }

    /** 空页与平台总数相冲突，按有限覆盖结束。 */
    @Test void emptyPageConflictsWithTotal() throws Exception {
        collect(start -> page(start,28,start,start == 0 ? 25 : 0));
        assertEquals(25,evidence.visitedPositions);
        assertTrue(evidence.paginationDrift);
        assertFalse(evidence.coverageComplete);
        assertNull(evidence.remainingPositions);
    }

    /** 错位页保留平台返回的偏移，但不增加已经核对的位置数。 */
    @Test void rejectsWrongOffset() {
        assertThrows(IOException.class, () -> collect(start -> page(start == 0 ? 0 : 1,40,start,25)));
        assertEquals(1,evidence.pages.getLast().start());
        assertEquals(25,evidence.visitedPositions);
        assertNull(evidence.remainingPositions);
    }

    /** 第二页整页重放，原始出现次数增加，唯一版本数维持在第一页的数量。 */
    @Test void rejectsReplayedPage() {
        assertThrows(IOException.class, () -> collect(start -> page(start,50,0,25)));
        assertEquals(50,evidence.visitedPositions);
        assertEquals(25,evidence.distinctVersions);
        assertTrue(evidence.paginationDrift);
        assertFalse(evidence.coverageComplete);
    }

    /** 页等待超时时，上页已核对的位置、平台分母与剩余数仍可读取。 */
    @Test void retainsPartialCoverageOnTimeout() {
        assertThrows(java.net.http.HttpTimeoutException.class, () -> collect(start -> {
            if (start != 0) throw new java.net.http.HttpTimeoutException("固定的第二页等待超时");
            return page(0,218,0,25);
        }));
        assertFalse(evidence.coverageComplete);
        assertEquals(25,evidence.visitedPositions);
        assertEquals(193,evidence.remainingPositions);
    }
}
