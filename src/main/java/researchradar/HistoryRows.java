/* JDBC 写入映射：在 HistoryDatabase 已持有迁移锁的事务中，按外键依赖顺序插入。 */
package researchradar;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;

/** 每个对象只借用当前事务的连接；行号直接取不可变列表的位置，回读可重建原顺序。
 * @param connection 调用者管理的 JDBC 会话 */
record HistoryRows(Connection connection) {
    /** @param history 已通过严格文件校验的领域对象
     * @throws SQLException 任一行受约束或数据库表示限制
     * @throws IOException 复杂值不能序列化 */
    void insert(CandidateHistory history) throws SQLException, IOException {
        for (int g = 0; g < history.candidates().size(); g++) {
            var entry = history.candidates().get(g);
            row("INSERT INTO candidate_group (g,identity) VALUES (?,?::jsonb)", g, json(entry.identity()));
            for (int s = 0; s < entry.sources().size(); s++) insertSource(g, s, entry.sources().get(s));
        }
        // 声明独立于候选组遍历，才能保留指向未收录 DOI 的证据。
        for (int c = 0; c < history.claims().size(); c++) {
            var claim = history.claims().get(c);
            row("INSERT INTO source_claim (c,channel,raw_id) VALUES (?,?,?)",
                    c, claim.local().channel().name(), claim.local().id());
            for (int k = 0; k < claim.identities().size(); k++)
                row("INSERT INTO claim_identity (c,k,identity) VALUES (?,?,?::jsonb)", c, k, json(claim.identities().get(k)));
        }
        for (int l = 0; l < history.legacy().size(); l++) {
            var old = history.legacy().get(l);
            row("INSERT INTO legacy_record (l,source,id,title,description,publication_date,link) VALUES (?,?,?,?,?,?,?)",
                    l, old.source(), old.id(), old.title(), old.description(), old.publicationDate(), old.link());
        }
    }

    /** 写入一个来源的字典后再建立时期与快照的关联，保证所有引用在写入时就有效。
     * @param g 组号
     * @param s 组内来源序号
     * @param evidence 保留原始身份的快照字典及观察时期 */
    private void insertSource(int g, int s, CandidateHistory.Evidence evidence) throws SQLException, IOException {
        row("INSERT INTO source_evidence (g,s,channel,raw_id) VALUES (?,?,?,?)",
                g, s, evidence.local().channel().name(), evidence.local().id());
        for (int n = 0; n < evidence.snapshots().size(); n++)
            row("INSERT INTO metadata_snapshot (g,s,n,metadata) VALUES (?,?,?,?::jsonb)",
                    g, s, n, json(evidence.snapshots().get(n)));
        for (int p = 0; p < evidence.periods().size(); p++) {
            var period = evidence.periods().get(p);
            row("INSERT INTO observation_period (g,s,p,first_sec,first_nano,last_sec,last_nano) VALUES (?,?,?,?,?,?,?)",
                    g, s, p, period.firstSeen().getEpochSecond(), period.firstSeen().getNano(),
                    period.lastSeen().getEpochSecond(), period.lastSeen().getNano());
            for (int n : period.snapshots())
                row("INSERT INTO period_snapshot (g,s,p,n) VALUES (?,?,?,?)", g, s, p, n);
        }
    }

    /** @return 带原始拼写、日期精度及有序数组的 JSON 参数 */
    private static String json(Object value) throws IOException {
        return HistoryDatabase.JSON.writeValueAsString(value);
    }

    /** @param sql 固定的 INSERT 模板，只将占位符交给驱动
     * @param values 对应列的整数、长整数或字符串，正文即使含引号也始终是数据
     * @throws SQLException 驱动或服务端拒绝写入 */
    private void row(String sql, Object... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            statement.executeUpdate();
        }
    }
}
