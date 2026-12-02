/* 领域结果测试：同一快照分别供代码读取及控制台展示，追加输入不能反向改变旧快照。 */
package researchradar;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 使用同一来源 ID 的两种身份观察检验分组边界、顺序、冲突和统计。 */
class CandidateGroupsResultTest {
    /** 构造一条合法的最小候选，允许测试控制自身 DOI。 */
    static DatasetCandidate row(String doi) {
        return new DatasetCandidate(DatasetCandidate.Channel.ZENODO, "001", doi, List.of("题名"),
                List.of(), null, Instant.EPOCH, "", null, "", "", "", List.of());
    }

    /** 直接核对对象的数值和报告的数值，并尝试修改最内层成员清单。 */
    @Test void snapshotFeedsReport() {
        var index = new CandidateGroups();
        var hit = new CandidateGroups.Observation(row("10.1/A"), List.of("题", "名"));
        index.add(List.of(hit, new CandidateGroups.Observation(row(""), List.of())));
        var result = index.result();
        index.add(List.of(hit));
        assertEquals(List.of(hit), result.groups().getFirst().rows());
        assertEquals(new CandidateGroups.Stats(1, 0, 1, 1, 2), result.stats());
        assertEquals(2, result.conflicts().getFirst().keys().size());
        assertThrows(UnsupportedOperationException.class, () -> result.groups().getFirst().rows().clear());
        var bytes = new ByteArrayOutputStream();
        CandidateGroups.print(result, new PrintStream(bytes));
        assertTrue(bytes.toString().contains("自身 DOI 身份组 1，跨来源重复组 0，缺 DOI 保守身份组 1，推荐候选组 1"));
        assertTrue(bytes.toString().contains("命中记录 1，逐词命中次数 2"));
    }
}
