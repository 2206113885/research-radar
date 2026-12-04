/* arXiv 输入适配器。只解释三个已知命名空间的直接子元素。 */
package researchradar;

import java.io.IOException;
import java.io.StringReader;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

/** 将一个完整 Atom feed 转成分页证据及版本对象，结构异常时拒收整批。 */
final class ArxivAtom {
    /** 比较命名空间 URI，因此 XML 作者选择的前缀可以变化。 */
    private static final String ATOM = "http://www.w3.org/2005/Atom";
    private static final String ARXIV = "http://arxiv.org/schemas/atom";
    private static final String SEARCH = "http://a9.com/-/spec/opensearch/1.1/";
    /** 编号同时支持新式年月编号和旧式学科/编号。错误 feed 使用的 api/errors 不会被接受。 */
    private static final Pattern ID = Pattern.compile(
            "https?://arxiv\\.org/abs/(" + ArxivPaper.BASE_PATTERN + ")(?:v([1-9][0-9]*))?");

    /** 页偏移和总数来自 OpenSearch，条数来自实际 entry。 */
    record Page(int start, int total, List<ArxivPaper> papers, List<String> comments) {}

    /** @param xml 已收齐的 UTF-8 响应 @return 全页证据 @throws IOException 格式错误或 XML 安全边界触发 */
    static Page parse(String xml) throws IOException {
        try {
            var factory = DocumentBuilderFactory.newNSInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new org.xml.sax.helpers.DefaultHandler());
            var root = builder.parse(new InputSource(new StringReader(xml))).getDocumentElement();
            if (!ATOM.equals(root.getNamespaceURI()) || !"feed".equals(root.getLocalName()))
                throw new IOException("缺少 Atom feed");
            var papers = new ArrayList<ArxivPaper>();
            var comments = new ArrayList<String>();
            for (var entry : children(root, ATOM, "entry")) {
                papers.add(paper(entry));
                var comment = children(entry, ARXIV, "comment");
                // 重复备注无法归为一份声明；论文元数据仍沿用原有解析规则。
                comments.add(comment.size()==1 ? comment.getFirst().getTextContent() : "");
            }
            int start = Integer.parseInt(required(root, SEARCH, "startIndex").strip());
            int total = Integer.parseInt(required(root, SEARCH, "totalResults").strip());
            if (start < 0 || total < 0) throw new IOException("OpenSearch 计数为负");
            return new Page(start, total, List.copyOf(papers),List.copyOf(comments));
        } catch (SAXException | ParserConfigurationException | RuntimeException invalid) {
            throw new IOException("arXiv XML 无法安全解析或字段格式错误", invalid);
        }
    }

    /** @return 直接子节点，避免误读作者等嵌套层中的同名元素。 */
    private static List<Element> children(Element parent, String namespace, String name) {
        var result = new ArrayList<Element>();
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element e && namespace.equals(e.getNamespaceURI()) && name.equals(e.getLocalName()))
                result.add(e);
        }
        return result;
    }

    /** 单值字段缺失时返回 null；重复字段无法确定原义。 */
    private static String optional(Element parent, String ns, String name) throws IOException {
        var values = children(parent, ns, name);
        if (values.size() > 1) throw new IOException("重复字段 " + name);
        return values.isEmpty() ? null : values.getFirst().getTextContent();
    }

    /** 必填文本通过空白检测后仍返回原文。 */
    private static String required(Element parent, String ns, String name) throws IOException {
        String text = optional(parent, ns, name);
        if (text == null || text.isBlank()) throw new IOException("缺少字段 " + name);
        return text;
    }

    /** @param e 单个 Atom entry @return 有身份、署名和类别证据的论文版本 */
    private static ArxivPaper paper(Element e) throws IOException {
        var url = required(e, ATOM, "id").strip();
        var id = ID.matcher(url);
        if (!id.matches()) throw new IOException("arXiv 错误条目或论文编号无效");
        String number = id.group(2);
        var authors = new ArrayList<String>();
        for (var author : children(e, ATOM, "author")) authors.add(required(author, ATOM, "name"));
        var categories = children(e, ATOM, "category").stream().map(c -> c.getAttribute("term")).toList();
        var primary = children(e, ARXIV, "primary_category");
        if (authors.isEmpty() || primary.size() != 1 || categories.stream().anyMatch(String::isBlank)
                || !categories.contains(primary.getFirst().getAttribute("term"))) throw new IOException("作者或类别缺失");
        String pdf = null;
        for (var link : children(e, ATOM, "link")) {
            if ("application/pdf".equals(link.getAttribute("type")) || "pdf".equals(link.getAttribute("title")))
                pdf = link.getAttribute("href");
            if ("alternate".equals(link.getAttribute("rel")) && "text/html".equals(link.getAttribute("type")))
                url = link.getAttribute("href");
        }
        // 官方样例的 entry.id 可以没有后缀；同一基础编号的版本化摘要链接仍能证明版本。
        var alternate = ID.matcher(url);
        if (!alternate.matches() || !alternate.group(1).equals(id.group(1)))
            throw new IOException("摘要链接与 arXiv 身份不符");
        if (number == null) number = alternate.group(2);
        if (number == null || alternate.group(2) != null && !number.equals(alternate.group(2)))
            throw new IOException("缺少可核对的版本或版本冲突");
        return new ArxivPaper(id.group(1), Integer.parseInt(number), required(e, ATOM, "title"),
                required(e, ATOM, "summary"), authors, primary.getFirst().getAttribute("term"), categories,
                Instant.parse(required(e, ATOM, "published").strip()).toString(),
                Instant.parse(required(e, ATOM, "updated").strip()).toString(),
                optional(e, ARXIV, "doi"), optional(e, ARXIV, "journal_ref"), url, pdf);
    }
}
