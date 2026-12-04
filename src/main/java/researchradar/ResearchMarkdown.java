/* 供研究者保存和复审的科研价值文档。所有外部文字在 Markdown 中按字面内容呈现。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;

/** 固定标题和逐项输出保留原报告信息，资料中的 HTML 或链接不作为活动内容。 */
final class ResearchMarkdown {
    private ResearchMarkdown() {}
    static String render(ResearchOpportunityStore.Report report) throws IOException {
        var text=new StringBuilder("# 科研价值与研究机会\n\n");
        block(text,"任务记录",HistoryDatabase.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(report.entry()));
        block(text,"证据 SHA-256",report.sha256());
        block(text,"Token 用量",report.usage()==null?"未知":report.usage().toString());
        var value=report.evaluation();
        if (value!=null) {
            block(text,"总体判断",value.path("decision").asText());
            json(text,"资源分类",value.get("classification"));
            json(text,"评价维度",value.get("dimensions"));
            for (var opportunity:value.path("opportunities")) {
                block(text,"研究选题",opportunity.path("titleZh").asText()+"\n"+opportunity.path("titleEn").asText());
                json(text,"研究设计与数据证据",opportunity);
            }
        }
        block(text,"实际发送的证据",report.evidence());
        return text.toString();
    }
    private static void json(StringBuilder out,String heading,JsonNode value) throws IOException {
        block(out,heading,HistoryDatabase.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value));
    }
    private static void block(StringBuilder out,String heading,String literal) {
        out.append("## ").append(heading).append("\n\n");
        literal.lines().forEach(line->out.append("    ").append(line).append('\n'));
        out.append('\n');
    }
}
