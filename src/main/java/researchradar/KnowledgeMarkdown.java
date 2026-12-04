/* 我的科研 Markdown 导出。文本按字面保存，文档不会将笔记中的 HTML、命令或链接渲染为活动内容。 */
package researchradar;

import com.fasterxml.jackson.databind.JsonNode;

/** 以固定段落导出个人字段、原始 AI 引用、资料定位和验证事项。 */
final class KnowledgeMarkdown {
    private KnowledgeMarkdown() {}

    /** @return 用缩进代码块表示用户及来源原文的文档 */
    static String render(JsonNode detail) {
        var output=new StringBuilder("# Research Radar · 我的科研\n");
        var item=detail.path("item");
        block(output,"个人研究标题",item.path("title").asText());
        block(output,"当前状态",item.path("status").asText());
        if (item.has("goal")) block(output,"研究目标",item.path("goal").asText());
        if (item.has("judgment")) block(output,"个人判断与计划",item.path("judgment").asText()+"\n\n"+item.path("plan").asText());
        for (var target:detail.at("/targets/items"))
            block(output,"关联资料",target.path("title").asText()+"\n"+target.path("kind").asText()+" "
                    +target.path("target_key").asText()+"\n"+target.path("href").asText());
        if (detail.has("original")) {
            var ref=detail.path("original");
            block(output,"原始 AI 分析引用",ref.path("originalTitle").asText()+"\n"+ref.path("href").asText()
                    +"\n选题位置 "+item.path("position").asInt()+" · "+item.path("model").asText()
                    +"\nSHA-256 "+item.path("evidence_hash").asText()+"\n"+ref.path("resource_version").asText());
            for (var row:ref.path("evidenceReferences"))
                block(output,"原证据引用",row.path("id").asText()+" "+row.path("type").asText()+" "
                        +row.path("owner").asText()+" "+row.path("version").asText()+" · "+row.path("record").asText()
                        +(row.path("sha256").asText().isEmpty()?"":" · SHA-256 "+row.path("sha256").asText()));
        }
        for (var note:detail.at("/notes/items")) {
            String heading=note.path("kind").asText().equals("TASK")
                    ? note.path("completed").asBoolean()?"验证事项 · 已完成":"验证事项 · 待完成" : "个人笔记";
            block(output,heading,note.path("title").asText()+"\n"+note.path("body").asText());
        }
        for (var change:detail.at("/changes/items"))
            block(output,"状态变化",change.path("previous").asText()+" → "+change.path("current").asText()
                    +"\n"+change.path("created_at").asText()+"\n"+change.path("reason").asText());
        return output.toString();
    }

    /** 缩进每一行，恶意围栏、原始 HTML 与危险链接也保持字面文本。 */
    private static void block(StringBuilder output,String heading,String text) {
        output.append("\n## ").append(heading).append("\n\n");
        for (var line:text.split("\\R",-1)) output.append("    ").append(line).append('\n');
    }
}
