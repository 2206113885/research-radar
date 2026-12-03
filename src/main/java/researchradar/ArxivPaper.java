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
    /** 新式编号和旧式学科/编号的公共语法；学科段不允许独立的点路径。 */
    static final String BASE_PATTERN = "(?:[0-9]{4}\\.[0-9]{4,5}|[A-Za-z]+(?:[.-][A-Za-z]+)*/[0-9]{7})";

    /** 根据库内身份重新校验链接，老记录也遵守同一规则。只接受官方 HTTP(S) 的精确版本路径，
     * 可带传统 .pdf 后缀。缺失、未标版本、域名或身份冲突时返回 null，原文仍在 pdfUrl。 */
    String verifiedPdfUrl() {
        if (version <= 0 || baseId == null || !baseId.matches(BASE_PATTERN) || pdfUrl == null) return null;
        String path = "arxiv.org/pdf/" + baseId + "v" + version;
        for (String scheme : List.of("https://", "http://")) {
            if (pdfUrl.equals(scheme + path) || pdfUrl.equals(scheme + path + ".pdf")) return "https://" + path;
        }
        return null;
    }

    /** 固定顺序，调用者不能通过集合引用修改已解析的版本。 */
    ArxivPaper {
        authors = List.copyOf(authors);
        categories = List.copyOf(categories);
    }
}
