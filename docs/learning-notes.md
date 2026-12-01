# V0.0.1 学习笔记：从一段文字到一个 Java 对象

## 1. 从入口追踪一次调用

打开 [Main.java](../src/main/java/researchradar/Main.java)。`package researchradar` 给类指定所属的包，`import` 让后面可以写 `Dataset` 这样的短类名。运行时传给 `java` 的完整名称是 `researchradar.Main`。

`main` 是 JVM 调用的入口。`public` 允许外部调用，`static` 让 JVM 可以通过类本身调用方法，`void` 表示方法没有返回值。`String[] args` 接收命令行参数，这个固定演示没有使用它。入口类的私有构造方法表明程序运行不需要先创建一个 Main 实例。

找到 `new Dataset(...)`。括号里的参数按位置传给构造方法，顺序是 ID、标题、描述、来源、发布日期、链接。前四项同为 String，误换顺序可能仍能编译；看注释中的参数名并用不同的值做测试，有助于发现此类错误。`dataset` 保存对象引用，后面调用方法时用它访问同一条记录。

## 2. 在领域类中对照字段与参数

打开 [Dataset.java](../src/main/java/researchradar/model/Dataset.java)。类是对“数据集有什么信息、可以怎么使用”的定义。入口创建的 DEMO-001 是一个具体对象。以 ID 为例，数据的路径是：

`"DEMO-001" → 构造参数 id → requireText 检查 → this.id 字段 → getId() 返回值`。

`String` 可以同时容纳字母、数字和连字符，例如标识 `"001"` 会保留前导零。标题、描述和来源也各有独立字段。`LocalDate.of(年, 月, 日)` 会校验日期是否存在，并以年月日表示结果。`URI.create(...)` 将文本解析为地址对象，只处理地址语法。日期、地址与普通文本在类型上可区分，传错类型时编译器能指出问题。

构造方法与类同名，并且没有返回类型。`this.id` 中的 `this` 指正在创建的对象。`requireText` 是私有辅助方法，统一处理四项文本。条件 `value == null || value.isBlank()` 先排除空引用，再检查空串或纯空白；通过时原样返回输入。日期与地址用 `Objects.requireNonNull` 在构造处检查，错误更靠近输入位置。

六个 getter 分别返回自己的字段。`private` 字段和公开 getter 组成了本版的封装边界。例如调用方写 `dataset.getTitle()` 即可读标题。字段是 `final`，构造完成后无法再次赋值；此处 String、LocalDate 和 URI 也都不可变。Java 的 `final` 对引用只限制重新绑定，若未来字段换为可变集合，则需要重新考虑如何保护它的内容。

## 3. 回到入口，观察输出

`formatDataset` 为六个读取结果加上标签。`String.join` 使用 `System.lineSeparator()` 把各项拼成一段文本，最后一次 `println` 将结果写到标准输出并结束这一行。模拟声明由入口单独打印，因为它说明的是此次演示的数据来源。领域模型由此可以独立使用，不需要知道终端的标签或换行方式。

## 4. 看懂测试在验证什么

[DatasetTest.java](../src/test/java/researchradar/model/DatasetTest.java) 也是一个有 `main` 的 Java 类。`testFieldValues` 创建记录，再用 `checkEqual` 核对六个 getter。测试刻意使用有前导零的 ID、含空格的标题、多行描述、单字来源和闰日，观察有效输入能否原样读回。`equals` 检查这些类型所表示的值，`==` 对对象引用比较的是身份。

`testMissingValues` 分别破坏一个构造参数：缺失 ID、空标题、纯空白描述、纯空白来源、缺失日期、缺失地址。`() -> new Dataset(...)` 是 lambda 表达式，作为 `Runnable` 传递，辅助方法可以决定何时运行它。`expectFailure` 在 `try` 内执行动作，在 `catch` 中拿到实际异常。`Class<? extends RuntimeException>` 表示一个运行时异常类型，如 `IllegalArgumentException.class`。类型匹配才通过；未抛异常或类型错误都会触发 `AssertionError`。

[MainTest.java](../src/test/java/researchradar/MainTest.java) 使用与演示不同的记录，逐字比较格式化结果和独立写出的预期文本。这样，即便某次修改把标题与来源的位置互换，仍能发现错误。测试与 Main 位于同一个包，可以调用没有 `public` 修饰的包内方法。两个测试入口都在所有检查完成后才打印通过消息。

## 5. 看懂编译与运行命令

完整命令见 [README](../README.md)。`javac` 把源码编译成 JVM 可以执行的 `.class` 字节码。`--release 21` 选择 Java 21 的语言级别、标准 API 和字节码目标。`-encoding UTF-8` 让编译器正确读取中文源码。`-d out/main` 把输出放到指定目录，编译器在里面按包名创建子目录。

`java -cp out/main researchradar.Main` 从类路径（JVM 搜索类的位置）加载入口。编译测试时 `-cp out/main` 让编译器找到领域类与入口类。`-d out/test` 单独保存测试产物。运行测试时，两处产物都需要，因此使用 `-cp out/main:out/test`。冒号是 macOS 和 Linux 的类路径分隔符。

若遇到 `release version 21 not supported`，先在同一终端执行 `javac -version`；若运行时提示 `UnsupportedClassVersionError`，检查 `java -version`。本机按照 README 选择 IDEA 自带的 JDK 后，两条命令都应显示 21。修改源码之后要重新编译，否则 JVM 仍会读取上次生成的字节码。

## 6. 动手改一次，再读一次失败信息

1. 在 Main 的构造参数中把标题改为“构建日志样本”。保留“模拟数据”声明。按 README 重新编译、运行，你会在“标题”一行看到新值。再运行测试，独立的测试样例仍应通过。
2. 暂时把刚才的标题改为 `"   "`。它是合法的 Java 字符串，可以编译。运行入口时，Dataset 会抛出提示 `title 必须包含非空白文本` 的异常。顺着堆栈依次找到检查方法、构造方法和传入该值的 Main。
3. 恢复一个有效标题，再编译运行。用 `git diff` 看源码中究竟改动了什么。`git status --short` 显示工作区的改动，编译产生的 `out/` 已被忽略。

本版的固定样例让你可以分别观察建模、展示与测试。它只能演示填写完整的一条记录，无法用来判断现实中的数据集是否可访问或适合研究。
