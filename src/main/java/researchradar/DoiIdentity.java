/* 身份模块：解析器和双源报告共用 DOI Handbook 的名称比较规则。 */
package researchradar;

/** 只比较元数据提供的裸 DOI 名称；原字符串仍归候选持有。 */
final class DoiIdentity {
    /** 两个平台元数据字段的筛选形式。占有量词可避免长前缀触发递归回溯。 */
    private static final java.util.regex.Pattern PLATFORM_NAME =
            java.util.regex.Pattern.compile("10\\.[0-9]++(?:\\.[0-9]++)*+/.++", java.util.regex.Pattern.DOTALL);

    /** 静态比较没有实例状态。 */
    private DoiIdentity() {}

    /** 检查平台 DOI 字段的基本外形，注册是否真实存在仍需注册机构证据。
     * @param raw 原始 DOI 名称
     * @return 是否同时含数字前缀、分隔符和非空白后缀 */
    static boolean isName(String raw) {
        // 两个平台都提供裸名称。先拒绝控制字符、空白和未配对代理项，再核对字段外形。
        // codePoints 将合法代理对合成一个补充码点，孤立代理项才会落在 SURROGATE 范围。
        return raw != null && raw.codePoints().noneMatch(c -> Character.isISOControl(c)
                || Character.isWhitespace(c) || Character.isSpaceChar(c)
                || Character.getType(c) == Character.SURROGATE) && PLATFORM_NAME.matcher(raw).matches();
    }

    /** @param raw 平台 DOI 字段的原文
     * @return 经基本语法核验的原文，可缺失
     * @throws IllegalArgumentException 字段有值但无法解释为 DOI 名称 */
    static String optionalName(String raw) {
        if (!raw.isEmpty() && !DoiIdentity.isName(raw)) {
            throw new IllegalArgumentException("DOI 名称无效：" + raw);
        }
        return raw;
    }

    /** 对调用方从 DOI 字段读到的名称按 UTF-16 序列逐位核对；代理对原样比较也就保留了非 BMP 码点。
     * @param left 第一个来源的原文
     * @param right 第二个来源的原文
     * @return 两个非空 DOI 仅在基本拉丁字母大小写上有差异或完全相同 */
    static boolean same(String left, String right) {
        return left != null && right != null && !left.isBlank() && key(left).equals(key(right));
    }

    /** 为已核验的 DOI 生成 Map 键，与 same 共用唯一的字符折叠实现。
     * @param name 非空 DOI 原文
     * @return 保留全部非 ASCII 大写字符和原 UTF-16 次序的比较值 */
    static String key(String name) {
        char[] units = name.toCharArray();
        for (int i = 0; i < units.length; i++) {
            units[i] = fold(units[i]);
        }
        return new String(units);
    }

    /** @param c 原文代码单元
     * @return 仅 A 到 Z 加上大小写编码差值，其余原样保留 */
    private static char fold(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }
}
