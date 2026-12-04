/* 关联纯领域回归。固定文本覆盖标识边界、原文、标签和作者自述语义。 */
package researchradar;

import java.util.LinkedHashSet;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static researchradar.RelationIdentity.Kind.*;

class RelationEvidenceTest {
    private final RelationEvidence.Origin source=new RelationEvidence.Origin("fixture","snapshot-1","a".repeat(64),7);

    /** DOI 只折叠 ASCII 大写；版本 DOI 后缀和 arXiv v1 完整保留。 */
    @Test void normalizesWithoutMergingVersions() {
        assertEquals(RelationIdentity.parse("10.12345/AbC.Ä",DOI),RelationIdentity.parse("https://doi.org/10.12345/ABC.%C3%84",DOI));
        assertNotEquals(RelationIdentity.parse("10.12345/abc.Ä",DOI),RelationIdentity.parse("10.12345/abc.ä",DOI));
        assertNotEquals(RelationIdentity.parse("10.12345/example",DOI),RelationIdentity.parse("10.12345/example.v1",DOI));
        assertEquals("hep-th/9901001v2",RelationIdentity.parse("http://arxiv.org/pdf/hep-th/9901001v2.pdf",ARXIV).label());
        assertNotEquals(RelationIdentity.parse("2607.06065",ARXIV),RelationIdentity.parse("2607.06065v1",ARXIV));
        assertEquals("owner/repo",RelationIdentity.parse("https://github.com/Owner/REPO/tree/main",GITHUB).value());
        assertNotEquals(RelationIdentity.parse("Owner/Data",HUB),RelationIdentity.parse("owner/data",HUB));
    }

    /** 任意地址、仿冒域名、授权路径和 traversal 不产生可联网的目标。 */
    @Test void rejectsUnsafeAndWrongPlatformIdentifiers() {
        for (String value : java.util.List.of("https://github.com.evil.invalid/owner/repo","https://github.com@evil.invalid/owner/repo",
                "https://github.com:444/owner/repo","https://github.com/owner/%2e%2e",
                "http://127.0.0.1/owner/repo","https://huggingface.co/owner/model",
                "https://doi.org/10.12345/%2e%2e","https://arxiv.org/pdf/2607.06065v0.pdf")) {
            assertNull(RelationIdentity.parse(value,null),value);
        }
    }

    /** PDF 普通提及保留页号和散列。只有作者明确标记的仓库地址才成为发布声明。 */
    @Test void distinguishesMentionFromExplicitLabel() {
        var edges=new LinkedHashSet<RelationEvidence>();
        RelationEvidence.mentions(edges,RelationEvidence.Type.MENTION,
                "Compare https://github.com/Owner/Repo. DOI:10.12345/ABC.",source);
        var first=edges.iterator().next();
        assertEquals("https://github.com/Owner/Repo.",first.raw());
        assertEquals("owner/repo",first.target().value());
        assertEquals(7,first.origin().page());
        assertEquals("a".repeat(64),first.origin().pdfSha256());
        assertTrue(edges.stream().allMatch(e->e.type()==RelationEvidence.Type.MENTION));
        edges.clear();
        RelationEvidence.releaseLabels(edges,"Notes. Code: https://github.com/Owner/Repo. Dataset: https://huggingface.co/datasets/Owner/Data",source);
        assertEquals(java.util.List.of(RelationEvidence.Type.REPRODUCTION,RelationEvidence.Type.HUB_DATASET),
                edges.stream().map(RelationEvidence::type).toList());
    }

    /** Hub 标签只登记线索，卡片 citation 字段独立记录引用。 */
    @Test void preservesHubTagAndCitation() throws Exception {
        var edges=new LinkedHashSet<RelationEvidence>();
        RelationEvidence.repository(edges,HistoryDatabase.JSON.readTree("""
                {"tags":["arxiv:hep-th/9901001","doi:10.12345/Something"],"citation":"cite https://doi.org/10.12345/Something"}
                """),true,source);
        assertEquals(java.util.List.of(RelationEvidence.Type.CLUE,RelationEvidence.Type.CLUE,RelationEvidence.Type.CITATION),
                edges.stream().map(RelationEvidence::type).toList());
        assertEquals("arxiv:hep-th/9901001",edges.iterator().next().raw());
    }
}
