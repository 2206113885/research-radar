/*
 * 查询模块：两个公开端点都支持双引号短语、OR 和 created 范围，各自的参数名由客户端指定。
 */
package researchradar;

import java.util.List;
import java.util.StringJoiner;

/** 把已经加载的词表和窗口写成检索表达式。此处只处理查询语言，URL 编码在传输前进行。 */
final class KeywordQuery {
    /** 方法只根据输入拼接字符串，无需保存对象状态。 */
    private KeywordQuery() {}

    /** 将整组短语限制在同一个 UTC 创建时间闭区间，保持配置顺序。
     * @param keywords 本轮启用的非空关键词列表
     * @param window 客户端与解析器共用的窗口
     * @return 尚未进行 URL 编码的表达式 */
    static String createdWithin(List<String> keywords, ScanWindow window) {
        var alternatives = new StringJoiner(" OR ", "(", ")");
        for (String keyword : keywords) {
            alternatives.add(quotePhrase(keyword));
        }
        return alternatives + " AND created:[" + window.start() + " TO " + window.end() + "]";
    }

    /** 先保护原文中的反斜杠，再转义双引号，避免用户短语提前结束。
     * @param phrase 单个关键词原文
     * @return 带外层双引号的检索短语 */
    static String quotePhrase(String phrase) {
        return "\"" + phrase.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
