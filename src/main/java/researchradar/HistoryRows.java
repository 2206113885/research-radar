/* JDBC 写入映射：在 HistoryDatabase 已持有状态行锁的事务中，按外键依赖顺序追加或延长观察时间。 */
package researchradar;

import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;

/** 每个对象只借用当前事务的连接；行号直接取不可变列表的位置，回读可重建原顺序。
 * @param connection 调用者管理的 JDBC 会话 */
record HistoryRows(Connection connection) {
    /** @param previous 锁内读取且已核验位置的旧历史，首次迁移传空历史
     * @param history 比较器或导入文件给出的预期状态
     * @throws SQLException 任一行受约束或数据库表示限制
     * @throws IOException 复杂值不能序列化 */
    void append(CandidateHistory previous, CandidateHistory history) throws SQLException, IOException {
        for (int g = 0; g < history.candidates().size(); g++) {
            var entry = history.candidates().get(g);
            var old = g < previous.candidates().size() ? previous.candidates().get(g) : null;
            if (entry == old) continue; // 比较器直接复用缺席组，无需遍历其快照字典。
            if (old == null) row("INSERT INTO candidate_group (g,identity) VALUES (?,?::jsonb)", g, json(entry.identity()));
            for (int s = 0; s < entry.sources().size(); s++) {
                var before = old != null && s < old.sources().size() ? old.sources().get(s) : null;
                var after = entry.sources().get(s);
                if (before != after) appendSource(g, s, before, after);
            }
        }
        // 声明独立于候选组遍历，才能保留指向未收录 DOI 的证据。
        for (int c = 0; c < history.claims().size(); c++) {
            var claim = history.claims().get(c);
            var old = c < previous.claims().size() ? previous.claims().get(c) : null;
            if (old == null) row("INSERT INTO source_claim (c,channel,raw_id) VALUES (?,?,?)",
                    c, claim.local().channel().name(), claim.local().id());
            for (int k = old == null ? 0 : old.identities().size(); k < claim.identities().size(); k++)
                row("INSERT INTO claim_identity (c,k,identity) VALUES (?,?,?::jsonb)", c, k, json(claim.identities().get(k)));
        }
        for (int l = previous.legacy().size(); l < history.legacy().size(); l++) {
            var old = history.legacy().get(l);
            row("INSERT INTO legacy_record (l,source,id,title,description,publication_date,link) VALUES (?,?,?,?,?,?,?)",
                    l, old.source(), old.id(), old.title(), old.description(), old.publicationDate(), old.link());
        }
    }

    /** 写入一个来源的字典后再建立时期与快照的关联，保证所有引用在写入时就有效。
     * @param g 组号
     * @param s 组内来源序号
     * @param before 同一位置的旧来源，首次发现为 null
     * @param evidence 保留原始身份的快照字典及观察时期 */
    private void appendSource(int g, int s, CandidateHistory.Evidence before, CandidateHistory.Evidence evidence) throws SQLException, IOException {
        if (before == null) row("INSERT INTO source_evidence (g,s,channel,raw_id) VALUES (?,?,?,?)",
                g, s, evidence.local().channel().name(), evidence.local().id());
        for (int n = before == null ? 0 : before.snapshots().size(); n < evidence.snapshots().size(); n++)
            row("INSERT INTO metadata_snapshot (g,s,n,metadata) VALUES (?,?,?,?::jsonb)",
                    g, s, n, json(evidence.snapshots().get(n)));
        int oldPeriods = before == null ? 0 : before.periods().size();
        // 历史时期均已封存，只有旧末期的 lastSeen 可延长；转换和回退都追加新时期。
        if (oldPeriods > 0) {
            var last = evidence.periods().get(oldPeriods - 1).lastSeen();
            if (!last.equals(before.periods().getLast().lastSeen()))
                row("UPDATE observation_period SET last_sec=?,last_nano=? WHERE g=? AND s=? AND p=?",
                        last.getEpochSecond(), last.getNano(), g, s, oldPeriods - 1);
        }
        for (int p = oldPeriods; p < evidence.periods().size(); p++) {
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

    /** @param sql 固定的单行写入模板，只将占位符交给驱动
     * @param values 对应列的整数、长整数或字符串，正文即使含引号也始终是数据
     * @throws SQLException 驱动或服务端拒绝写入 */
    private void row(String sql, Object... values) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
            if (statement.executeUpdate() != 1) throw new SQLException("历史行写入数量应为 1");
        }
    }
}
