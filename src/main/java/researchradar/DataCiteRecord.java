/*
 * 预览模型：DataCiteResponseParser 将 DOI 元数据映射到这里，DataCiteScanCommand 只读这些字段。
 */
package researchradar;

import java.net.URI;
import java.time.Instant;
import java.util.List;

/** 一个通过类型和窗口校验的 DataCite 候选。数组与日期保留来源提供的信息，供本轮展示。
 * @param doi DOI 原文，表示被索引的资源
 * @param titles 按提交顺序排列的非空白标题，包括译名等附加标题
 * @param descriptions 所有非空白描述，空列表表示缺失
 * @param publication 出版日期或出版年份及出处，缺失时为 null
 * @param created DataCite 系统创建这条 DOI 记录的时刻
 * @param repositoryId 注册仓储的 client ID，缺失时为空串
 * @param landingPage 仓储声明的 HTTP(S) 页面地址，缺失时为 null */
record DataCiteRecord(String doi, List<String> titles, List<String> descriptions, Publication publication,
                      Instant created, String repositoryId, URI landingPage) {
    /** 日期用原文保存，使年、年月、日和带时间的值都能原样展示。
     * @param field 采用的字段名，方便区分原始 Issued 日期与后备字段
     * @param value 响应提供的出版值 */
    record Publication(String field, String value) {}

    /** 固定两个多值字段，解析完后修改临时列表不会影响预览。
     * @param doi DOI 原文
     * @param titles 至少一个有效标题
     * @param descriptions 可为空的描述列表
     * @param publication 可缺失的出版值
     * @param created 用于核对窗口的 UTC 时间点
     * @param repositoryId 可缺失的仓储账户标识
     * @param landingPage 元数据中的落地页 */
    DataCiteRecord {
        titles = List.copyOf(titles);
        descriptions = List.copyOf(descriptions);
    }

    /** 优先使用注册仓储账户，仅在账户缺失时把已核对的 Zenodo 页面主机用作线索。
     * @return 本条有 Zenodo 仓储线索时为真，用于本页计数 */
    boolean possiblyZenodo() {
        if (!repositoryId.isEmpty()) {
            return "cern.zenodo".equalsIgnoreCase(repositoryId);
        }
        return landingPage != null && ("zenodo.org".equalsIgnoreCase(landingPage.getHost())
                || "www.zenodo.org".equalsIgnoreCase(landingPage.getHost()));
    }
}
