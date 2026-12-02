/* 候选查询值对象：在进入 JDBC 事务前解释 HTTP 参数，并限制可用的排序模板。 */
package researchradar;

/** 保存已校验的查询条件，两个 SQL 语句复用同一组值。
 * @param phrase 搜索原文，空串表示不限文本 @param channel 渠道原名，空串表示不限渠道
 * @param order 仅由本类的固定分支选出的 SQL 排序片段 */
record WebCandidateQuery(String phrase, String channel, Order order) {
    /** SQL 标识符不能当成数据绑定；枚举把外部 sort 与可信的 SQL 表达式隔开。 */
    enum Order {
        ID("ranked.g"), FIRST("ranked.first_sec DESC, ranked.first_nano DESC, ranked.g"),
        LAST("ranked.last_sec DESC, ranked.last_nano DESC, ranked.g");

        /** 内外两层查询复用同一排序，最后一键始终是唯一组号。 */
        final String sql;

        /** @param sql 开发者固定的 ORDER BY 表达式 */
        Order(String sql) { this.sql = sql; }
    }

    /** 仅表示已知 HTTP 参数非法；错误消息可直接展示，不包含用户输入。 */
    static final class InvalidParameter extends RuntimeException {
        /** Java 异常的序列化版本。 */
        private static final long serialVersionUID = 1L;
        /** @param message 参数规则的固定中文说明 */
        InvalidParameter(String message) { super(message); }
    }

    /** @param q 已解码的原文，省略时为空串 @param channel 缺省为 null @param sort 缺省为 id-asc
     * @return 可直接用于绑定的查询值 @throws InvalidParameter 不支持的取值、过长文本或 NUL */
    static WebCandidateQuery parse(String q, String channel, String sort) {
        // 按 Unicode 码点计算上限，补充平面字符只占一个位置；先检查原长再处理空白。
        if (q.codePointCount(0, q.length()) > 200 || q.indexOf(0) >= 0)
            throw new InvalidParameter("q 最多 200 个 Unicode 码点且不能包含 NUL");
        if (channel != null && !channel.equals("ZENODO") && !channel.equals("DATACITE"))
            throw new InvalidParameter("channel 取值为 ZENODO 或 DATACITE");
        Order order = switch (sort) {
            case "id-asc" -> Order.ID;
            case "firstSeen-desc" -> Order.FIRST;
            case "lastSeen-desc" -> Order.LAST;
            default -> throw new InvalidParameter("sort 取值为 id-asc、firstSeen-desc 或 lastSeen-desc");
        };
        return new WebCandidateQuery(q.isBlank() ? "" : q, channel == null ? "" : channel, order);
    }
}
