/*
 * 领域模型模块的独立测试入口：直接调用 Dataset 的公开构造方法与读取方法，
 * 使用 JDK 提供的 AssertionError 报告失败，在命令行即可运行。
 */
package researchradar.model;

import java.net.URI;
import java.time.LocalDate;

/** 检查记录能否完整保存输入，以及构造方法能否在缺少必要信息时立即报错。 */
public final class DatasetTest {
    /** 多个用例共用一个合法的闰日，避免无关的日期错误干扰其他字段的测试。 */
    private static final LocalDate DATE = LocalDate.of(2024, 2, 29);
    /** 测试用地址只作为值传递，构造对象不依赖网络。 */
    private static final URI LINK = URI.create("https://example.org/test");

    /** 此类以静态方法组织测试，用私有构造方法避免无意义的实例化。 */
    private DatasetTest() {
    }

    /**
     * 依次执行正常和异常用例。断言失败会中止进程，终端可看到错误位置。
     * @param args JVM 传入的参数，测试输入直接写在用例中
     * @throws AssertionError 任一用例的实际行为不符合预期时抛出
     */
    public static void main(String[] args) {
        testFieldValues();
        testMissingValues();
        System.out.println("DatasetTest 通过（字段读取、边界值、缺失值）");
    }

    /**
     * 检查六项输入经过构造与读取后是否保真，包括前导零、首尾空格、换行、单字来源和闰日。
     * @throws AssertionError 任一字段的值发生变化时抛出
     */
    private static void testFieldValues() {
        Dataset dataset = new Dataset("001", " 标题 ", " 第一行\n第二行\t", "库", DATE, LINK);
        // equals 比较值，适用于 String、LocalDate 和 URI；用 == 会比较是否为同一对象。
        checkEqual("id", "001", dataset.getId());
        checkEqual("title", " 标题 ", dataset.getTitle());
        checkEqual("description", " 第一行\n第二行\t", dataset.getDescription());
        checkEqual("有描述", true, dataset.hasDescription());
        checkEqual("source", "库", dataset.getSource());
        checkEqual("publicationDate", DATE, dataset.getPublicationDate());
        checkEqual("link", LINK, dataset.getLink());
    }

    /**
     * 每次只换掉一个字段。五项必填字段继续报错，描述的不同缺失形式都能安全读回。
     * @throws AssertionError 构造、缺失值或异常类型与约定不符
     */
    private static void testMissingValues() {
        // () -> ... 表示一段稍后运行的动作。延迟执行才能在辅助方法内部检查异常。
        expectFailure("id", IllegalArgumentException.class,
                () -> new Dataset(null, "题", "文", "源", DATE, LINK));
        expectFailure("title", IllegalArgumentException.class,
                () -> new Dataset("1", "", "文", "源", DATE, LINK));
        for (String absent : new String[]{null, "", " \t\r\n　"}) {
            Dataset record = new Dataset("1", "题", absent, "源", DATE, LINK);
            checkEqual("description", "", record.getDescription());
            checkEqual("缺描述", false, record.hasDescription());
        }
        expectFailure("source", IllegalArgumentException.class,
                () -> new Dataset("1", "题", "文", "\n", DATE, LINK));
        expectFailure("publicationDate", NullPointerException.class,
                () -> new Dataset("1", "题", "文", "源", null, LINK));
        expectFailure("link", NullPointerException.class,
                () -> new Dataset("1", "题", "文", "源", DATE, null));
    }

    /**
     * 比较字段值，失败时给出对应字段与两侧的值，便于查找错误。
     * @param field 要检查的字段名
     * @param expected 非空预期值
     * @param actual 读取到的实际值
     * @throws AssertionError 实际值与预期不等时抛出
     */
    private static void checkEqual(String field, Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError(field + " 预期为「" + expected + "」，实际为「" + actual + "」");
        }
    }

    /**
     * 运行动作并检查它抛出的异常。正常返回也属于用例失败。
     * @param field 本次故意传入无效值的字段名
     * @param expectedType 预期的运行时异常类型
     * @param action 尝试构造无效记录的动作
     * @throws AssertionError 动作正常返回或实际异常与预期类型不符时抛出
     */
    private static void expectFailure(String field, Class<? extends RuntimeException> expectedType,
                                      Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            // isInstance 检查实际异常是否属于预期类型，保留意外异常作为错误原因。
            if (!expectedType.isInstance(ex)) {
                throw new AssertionError(field + " 的异常类型不符合预期", ex);
            }
            return;
        }
        throw new AssertionError(field + " 缺失时应拒绝创建记录");
    }
}
