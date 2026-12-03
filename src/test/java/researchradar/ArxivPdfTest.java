/* 全文地址仅在内存中校验。固定输入同时验证原文保留和从身份派生的地址。 */
package researchradar;

import java.io.IOException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 链接证据与论文编号必须指向同一版本，校验本身完全离线。 */
class ArxivPdfTest {
    /** 替换合成 Atom 页的 PDF 地址，并由正式解析器读取。 */
    private static ArxivPaper paper(String raw) throws IOException {
        return ArxivAtom.parse(ArxivScanTest.xml().replace("https://arxiv.org/pdf/2612.01234v1",raw)).papers().getFirst();
    }

    /** 基础编号、版本、来源和路径均精确匹配，未版本化地址也只作为平台原文展示。 */
    @ParameterizedTest
    @ValueSource(strings = {"https://arxiv.org/pdf/2612.01235v1", "https://arxiv.org/pdf/2612.01234v2",
            "https://example.invalid/pdf/2612.01234v1", "https://arxiv.org/pdf/2612.01234",
            "https://arxiv.org/pdf/2612.01234v1?source=sample", "file:///sample.pdf", "javascript:void(0)",
            "//arxiv.org/pdf/2612.01234v1", "https://name@arxiv.org/pdf/2612.01234v1"})
    void keepsUnverifiedAddressAsText(String raw) throws IOException {
        var paper = paper(raw);
        assertEquals(raw,paper.pdfUrl());
        assertNull(paper.verifiedPdfUrl());
    }

    /** 允许旧式编号及传统 .pdf 后缀，输出仍是按身份重新构造的唯一 HTTPS 地址。 */
    @Test void normalizesVerifiedModernAndLegacyTargets() throws IOException {
        assertEquals("https://arxiv.org/pdf/2612.01234v1",paper("http://arxiv.org/pdf/2612.01234v1.pdf").verifiedPdfUrl());
        var old = ArxivAtom.parse(ArxivScanTest.xml().replace("2612.01234v1","hep-th/9901234v3")).papers().getFirst();
        assertEquals("https://arxiv.org/pdf/hep-th/9901234v3",old.verifiedPdfUrl());
    }

    /** 没有 PDF 元素的合法论文仍能收录，两个地址值都为空。 */
    @Test void acceptsMissingLink() throws IOException {
        var p = ArxivAtom.parse(ArxivScanTest.xml().replaceAll("(?m)^.*application/pdf.*$","")).papers().getFirst();
        assertNull(p.pdfUrl());
        assertNull(p.verifiedPdfUrl());
    }
}
