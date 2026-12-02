/* 只读领域模型：两个来源交付同一种候选，公共报告无需了解平台 JSON。 */
package researchradar;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** 一次发现所取得的元数据快照。渠道、仓储与资源 DOI 各有独立字段。
 * @param channel 发现渠道，同时给出创建事件的含义
 * @param recordId 该渠道的原始记录标识
 * @param doi 记录自身的 DOI 原文，缺失为空串
 * @param titles 每个标题单独保留
 * @param descriptions 每段描述单独保留，允许空列表
 * @param publication 出版值、出处和精度，缺失为 null
 * @param created 渠道创建事件所在的 UTC 时刻
 * @param repository 来源提供的仓储账户或可核实的平台名，缺失为空串
 * @param landingPage 页面地址，缺失为 null
 * @param conceptDoi 平台明确声明的概念 DOI，缺失为空串
 * @param version 提交者给出的版本标签，缺失为空串
 * @param versionIndex Zenodo relations.version 的索引原值，缺失为空串
 * @param relations 从本条资源指向其他 DOI 的显式版本关系 */
record DatasetCandidate(Channel channel, String recordId, String doi, List<String> titles,
                        List<String> descriptions, PublicationDate publication, Instant created,
                        String repository, URI landingPage, String conceptDoi, String version,
                        String versionIndex, List<VersionRelation> relations) {
    /** 渠道枚举绑定事件定义，调用方无需根据仓储账户猜测 created 的含义。 */
    enum Channel {
        ZENODO("Zenodo", "Zenodo 仓储记录创建"), DATACITE("DataCite", "DataCite 系统 DOI 记录创建");

        /** 报告中的渠道名称。 */
        final String label;
        /** 创建时间对应的系统事件。 */
        final String createdEvent;

        /** @param label 平台名
         * @param createdEvent 平台 created 的业务含义 */
        Channel(String label, String createdEvent) {
            this.label = label;
            this.createdEvent = createdEvent;
        }
    }

    /** 有向关系保留其方向和目标名称，概念与版本可以各自拥有 DOI。
     * @param type 平台给出的版本关系名
     * @param doi 目标 DOI 原文 */
    record VersionRelation(String type, String doi) {
        /** 有向边需要关系名和可比较的目标 DOI。 */
        VersionRelation {
            if (type == null || type.isBlank() || !DoiIdentity.isName(doi)) {
                throw new IllegalArgumentException("版本关系需要类型和目标 DOI");
            }
        }
    }

    /** 复制三个列表，避免解析器的临时集合改变已经交付的结果。 */
    DatasetCandidate {
        // 构造边界也服务于非 JSON 调用者。身份和创建事件是每次发现的必要证据。
        Objects.requireNonNull(channel, "发现渠道");
        Objects.requireNonNull(created, "创建时间");
        if (recordId == null || recordId.isBlank()) {
            throw new IllegalArgumentException("来源 ID 不能为空");
        }
        DoiIdentity.optionalName(Objects.requireNonNull(doi, "自身 DOI"));
        DoiIdentity.optionalName(Objects.requireNonNull(conceptDoi, "概念 DOI"));
        Objects.requireNonNull(repository, "仓储");
        Objects.requireNonNull(version, "版本");
        Objects.requireNonNull(versionIndex, "版本序号");
        titles = List.copyOf(titles);
        if (titles.isEmpty() || titles.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("候选需要非空标题");
        }
        descriptions = List.copyOf(descriptions);
        relations = List.copyOf(relations);
    }
}
