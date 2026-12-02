/* 分页协议：适配器从不可信的链接中只读取一个编号。 */
package researchradar;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.OptionalInt;

/** 两个平台指定不同参数名，使用同样的唯一正整数校验。 */
final class PageNumbers {
    /** 工具类无实例状态。 */
    private PageNumbers() {}

    /** @param raw 响应给出的链接原文
     * @param name 平台定义的页号键
     * @return 链接中的唯一页号
     * @throws IOException 链接无法核验 */
    static OptionalInt read(String raw, String name) throws IOException {
        try {
            URI link = URI.create(raw);
            if (link.getRawQuery() == null || (link.isAbsolute() && !ZenodoDatasetParser.isHttpAddress(link))) {
                throw new IOException("links.next 需要带查询参数的 HTTP(S) 或相对链接");
            }
            // 先按结构分隔，再分别解码。q 内编码的 &page= 只是普通查询文字。
            OptionalInt page = OptionalInt.empty();
            for (String parameter : link.getRawQuery().split("&")) {
                String[] pair = parameter.split("=", 2);
                if (!name.equals(URLDecoder.decode(pair[0], StandardCharsets.UTF_8))) {
                    continue;
                }
                String number = pair.length == 2 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
                if (page.isPresent() || !number.matches("[1-9][0-9]*")) {
                    throw new IOException("links.next 需要唯一的正整数 " + name);
                }
                page = OptionalInt.of(Integer.parseInt(number));
            }
            if (page.isEmpty()) {
                throw new IOException("links.next 缺少 " + name);
            }
            return page;
        } catch (IllegalArgumentException invalid) {
            throw new IOException("links.next 的 URI 或 page 无效", invalid);
        }
    }

}
