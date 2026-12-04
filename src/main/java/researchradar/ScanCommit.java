/* JDBC 来源事件提交。只有已经发出 COMMIT 且无法判定其结果时才使用待确认状态。 */
package researchradar;

import java.sql.Connection;
import java.sql.SQLException;

/** 供论文、仓库写事务和统一扫描共享的提交边界。 */
final class ScanCommit {
    /** 只提供事务方法。 */
    private ScanCommit() {}

    /** @throws SQLException 明确拒绝提交，或用 Unconfirmed 标识响应不足以判定的情况 */
    static void confirm(Connection connection) throws SQLException {
        try {
            connection.commit();
        } catch (SQLException failure) {
            String state = failure.getSQLState();
            if (state != null && (state.startsWith("23") || state.startsWith("40") && !state.equals("40003")))
                throw failure;
            throw new Unconfirmed(failure);
        }
    }

    /** 事务可能已完成，调用者可以用该轮主键独立核对。 */
    static final class Unconfirmed extends SQLException {
        private static final long serialVersionUID = 1L;
        /** @param cause JDBC 未能提供确定结论的提交异常 */
        Unconfirmed(SQLException cause) { super("来源历史提交结果待确认", cause.getSQLState(), cause); }
    }
}
