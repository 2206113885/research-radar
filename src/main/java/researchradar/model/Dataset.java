/*
 * 领域模型模块：定义一条数据集记录的结构与构造规则。
 * Main 创建和读取记录，DatasetTest 直接检验这些规则。
 */
package researchradar.model;

import java.net.URI;
import java.time.LocalDate;
import java.util.Objects;

/**
 * 表示一份科研数据集的基本信息。把相关字段放进同一个对象后，调用方可以整体传递一条记录。
 * 构造时一次填全信息，随后只提供读取方法。类不能被继承，字段也都是不可变类型，
 * 因此不同调用方可以共享同一条记录，无须担心其中一方改动它。
 */
public final class Dataset {
    /** 记录的标识。用字符串保留来源可能使用的字母、连字符和前导零。 */
    private final String id;
    /** 供人阅读的名称，用于展示数据集的主题。 */
    private final String title;
    /** 对内容的文字介绍，用于解释仅凭标题难以表达的信息。 */
    private final String description;
    /** 来源名称，用于说明记录来自哪个平台或目录。 */
    private final String source;
    /** 发布的日历日期。LocalDate 只表示年月日，符合此处的精度。 */
    private final LocalDate publicationDate;
    /** 数据集地址。URI 保存结构化的地址值，创建或读取它都不会发起请求。 */
    private final URI link;

    /**
     * 建立一条字段齐全的记录。先检查传入的值，再将其保存到对应字段。
     * @param id 记录标识
     * @param title 数据集标题
     * @param description 数据集内容介绍
     * @param source 来源名称
     * @param publicationDate 发布日期
     * @param link 数据集地址
     * @throws IllegalArgumentException 任一文本参数为 null、空串或纯空白时抛出
     * @throws NullPointerException 日期或地址为 null 时抛出
     */
    public Dataset(String id, String title, String description, String source,
                   LocalDate publicationDate, URI link) {
        // this.id 指当前对象的字段，右侧 id 是调用方传入的参数。
        // 四个文本字段共用一条检查规则，字段名使异常信息能指出需要修改哪项输入。
        this.id = requireText(id, "id");
        this.title = requireText(title, "title");
        this.description = requireText(description, "description");
        this.source = requireText(source, "source");
        // 日期与地址已有专门的类型；requireNonNull 在值缺失时立即抛出异常。
        this.publicationDate = Objects.requireNonNull(publicationDate, "publicationDate 不能为空");
        this.link = Objects.requireNonNull(link, "link 不能为空");
    }

    /**
     * 检查必填文本，并原样返回通过检查的值，让构造方法可以直接赋值。
     * @param value 待检查的输入
     * @param fieldName 出错时要提示的字段名
     * @return 调用方提供的原始文本，保留其中的空格和换行
     * @throws IllegalArgumentException 输入缺失或全部由空白字符组成时抛出
     */
    private static String requireText(String value, String fieldName) {
        // || 从左向右短路求值。值为 null 时会跳过 isBlank()，避免对空引用调用方法。
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " 必须包含非空白文本");
        }
        return value;
    }

    /**
     * 读取构造时保存的标识。
     * @return 记录标识
     */
    public String getId() {
        return id;
    }

    /**
     * 读取供人阅读的名称。
     * @return 数据集标题
     */
    public String getTitle() {
        return title;
    }

    /**
     * 读取内容简介。
     * @return 数据集描述
     */
    public String getDescription() {
        return description;
    }

    /**
     * 读取记录的出处。
     * @return 来源名称
     */
    public String getSource() {
        return source;
    }

    /**
     * 读取发布日期。
     * @return 只包含年月日的日期值
     */
    public LocalDate getPublicationDate() {
        return publicationDate;
    }

    /**
     * 读取记录指向的地址。
     * @return 构造时保存的 URI
     */
    public URI getLink() {
        return link;
    }
}
