/* 通过最终 JAR 检查增量排序契约，不改旧调用的默认顺序。 */
package researchradar;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** 把 Run ID 的顺序故意设为与实际启动相反，并覆盖同秒、纳秒及缺值。 */
class WorkbenchRunOrderIT extends WebJarTestServer {
    /** 明确指定排序时先选时间，再以 Run ID 决胜；缺时间最后出现。 */
    @Test void ordersByEventInstant() throws Exception {
        database.importHistory(CandidateHistory.empty());
        try (var statement = connection.createStatement()) {
            statement.execute("""
                    INSERT INTO scan_run(run_id,event,markdown) VALUES
                    ('a','{}',''),('z','{"startedAt":"2026-01-01T00:00:00Z"}',''),
                    ('y','{"startedAt":"2026-01-01T00:00:00.000000001Z"}',''),
                    ('b','{"startedAt":"2026-01-01T00:00:00.000000001Z"}','')
                    """);
        }
        start();
        assertEquals("a", get("runs?size=1", 200).at("/items/0/runId").asText());
        var rows = get("runs?sort=startedAt-desc", 200).required("items");
        assertEquals("b", rows.get(0).required("runId").asText());
        assertEquals("y", rows.get(1).required("runId").asText());
        assertEquals("z", rows.get(2).required("runId").asText());
        assertEquals("a", rows.get(3).required("runId").asText());
        get("runs?sort=other", 400);
    }
}
