/* 论文领域模块。Atom 解析器产生版本值，数据库以基础编号聚合各版本。 */
package researchradar;

import java.util.List;

/** 一次发布的预印本元数据。作者与类别保留原顺序，时间使用可往返的 ISO 文本。
 * @param baseId 无版本后缀的 arXiv 编号 @param version 正整数版本号
 * @param title 标题原文 @param summary 摘要原文 @param authors 署名顺序
 * @param primaryCategory 主类别 @param categories 含交叉收录的完整类别
 * @param published 首次提交时间 @param updated 最近修订时间
 * @param doi 可空的 DOI @param journal 可空的正式出版说明
 * @param abstractUrl 摘要页 @param pdfUrl 可空的全文链接 */
record ArxivPaper(String baseId, int version, String title, String summary, List<String> authors,
                  String primaryCategory, List<String> categories, String published, String updated,
                  String doi, String journal, String abstractUrl, String pdfUrl) {
    /** 固定顺序，调用者不能通过集合引用修改已解析的版本。 */
    ArxivPaper {
        authors = List.copyOf(authors);
        categories = List.copyOf(categories);
    }
}
