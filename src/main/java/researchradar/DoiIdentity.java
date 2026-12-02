/* 身份模块：解析器和双源报告共用 DOI Handbook 的名称比较规则。 */
package researchradar;

/** 只比较元数据提供的裸 DOI 名称；原字符串仍归候选持有。 */
final class DoiIdentity {
    /** 静态比较没有实例状态。 */
    private DoiIdentity() {}

    /** 检查平台 DOI 字段的基本外形，注册是否真实存在仍需注册机构证据。
     * @param raw 原始 DOI 名称
     * @return 是否同时含数字前缀、分隔符和非空白后缀 */
    static boolean isName(String raw) {
        return raw != null && raw.matches("10\\.[0-9]+(?:\\.[0-9]+)*/\\S+");
    }

    /** 对调用方从 DOI 字段读到的名称按 UTF-16 序列逐位核对；代理对原样比较也就保留了非 BMP 码点。
     * @param left 第一个来源的原文
     * @param right 第二个来源的原文
     * @return 两个非空 DOI 仅在基本拉丁字母大小写上有差异或完全相同 */
    static boolean same(String left, String right) {
        if (left == null || right == null || left.isBlank() || left.length() != right.length()) {
            return false;
        }
        for (int i = 0; i < left.length(); i++) {
            if (fold(left.charAt(i)) != fold(right.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /** @param c 原文代码单元
     * @return 仅 A 到 Z 加上大小写编码差值，其余原样保留 */
    private static char fold(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }
}
