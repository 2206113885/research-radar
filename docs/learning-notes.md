# V0.0.3 学习笔记

## 跟一次“持续集成”的查询

运行 `java -cp out/main researchradar.Main '  持续集成  '`。终端的 shell 用引号把含空格的内容当作一个参数，引号本身会被去掉。Java 启动器找到主类后调用 `main(String[] args)`。此时 `args.length` 是 1，`args[0]` 含有两端的空格。省略关键词时长度是 0，所以入口先看长度，再决定是否读取第一个元素。输入 `代码 审查` 会产生两个参数，程序打印用法并返回。

`strip()` 从字符串两端去掉 Java 认定的空白字符，保留中间的文字和空格。这样入口回显的是“持续集成”。构造筛选器时还会拒绝空引用、空串和纯空白字符串。空串是每个字符串的子串，如果允许它进入比较，所有记录都会意外命中。

在 [DatasetFilter.java](../src/main/java/researchradar/filter/DatasetFilter.java) 的循环里，第一条记录的标题和描述都找不到“持续集成”，收集列表仍为空。第二条的标题是“构建日志样本”，描述里却有“一次持续集成构建”。`contains` 检查连续子串，描述满足条件，于是 `matches.add(dataset)` 追加这个对象的引用。第三条也跳过。循环中的 `||` 表示任一字段命中即可，标题已命中时会跳过描述检查，每条输入最多追加一次。

`new ArrayList<>()` 为每次调用创建一个空列表。增强 for 按输入顺序读，`add` 总是追加在结果末尾，因而选出多条时相对顺序自然保留。最后的 `List.copyOf(matches)` 固定结果的列表结构。原目录、输入快照和结果可以共享同一个不可变的 DEMO-002。入口此时从结果读到 1，从目录读到 3。

## 为什么两侧都用 Locale.ROOT

测试记录的标题含有 `INDEX`。关键词 `index` 与原标题直接比较会漏检。`toLowerCase(Locale.ROOT)` 返回按语言中立规则转换的小写文本。筛选器构造时转换关键词一次，读取标题或描述时再用同一规则转换字段，然后调用 `contains`。Java 字符串不可变，展示时仍能读到原来的大写标题。

不指定地区时，`toLowerCase()` 使用进程的默认语言环境。在土耳其语环境下，大写 `I` 会转为无点的 `ı`，与英文小写 `i` 不同。[DatasetFilterTest.java](../src/test/java/researchradar/filter/DatasetFilterTest.java) 暂时将默认环境设为土耳其语，再分别用小写和大写关键词查询，最后在 `finally` 中恢复环境。

## 试着预测查询结果

“样本”出现在三个标题里，结果应为 3 条。“缺陷”可以找到 DEMO-003，换用同义表达“故障”就会漏检，因为样例里没有这两个连续的字。子串匹配也没有词边界，例如在英文测试文本 `Index` 里搜索 `dex` 也会命中。关键词的含义与文本的字面匹配有时并不一致。

要探索匹配规则，先修改筛选器测试的标题或描述，再按 README 重新编译并运行该测试。规则写在筛选器中，可以用几条英文记录做实验，同时沿用原目录、模拟样例和展示代码。

## V0.0.2 学习笔记（对应当时版本）

### 跟着第二条记录走一遍

先看 [Main.java](../src/main/java/researchradar/Main.java) 里构造 DEMO-002 的地方。`new Dataset(...)` 先构造一条完整的记录，`catalog.add(...)` 再接收它的引用。两次调用结束后，这条记录已经排在 DEMO-001 后面。此时目录的 `size()` 是 2。记录有哪些字段由 `Dataset` 决定，排在第几位由目录的添加顺序决定。

### 一行字段声明里的三个选择

~~~java
private final List<Dataset> datasets = new ArrayList<>();
~~~

- `List<Dataset>` 是带有类型参数的有序列表。尖括号告诉编译器这里的元素类型是 `Dataset`。例如，尝试添加字符串会在编译时出错，取出元素可以直接当作 `Dataset` 使用。`null` 能赋给引用类型，因此需要在 `add` 中单独检查。
- `List` 是接口，定义 `add`、`size` 和按顺序遍历等操作。`ArrayList` 是用可增长数组实现这些操作的具体类。左边的接口表达目录需要哪些能力，右边的 `new` 创建真正存放引用的对象；`<>` 让编译器从左侧推断元素类型。
- `private` 把字段访问限制在目录内部，`final` 保证字段始终引用同一个列表。列表的内容仍可通过 `add` 增长，每个目录实例都有自己的这份状态。

### 从添加到遍历

跟进 [DatasetCatalog.java](../src/main/java/researchradar/model/DatasetCatalog.java)。`Objects.requireNonNull` 返回传入的非空引用，随后 `datasets.add` 将引用放到列表末尾。如果输入是 `null`，参数求值就会抛出异常，列表仍保持原样。`size()` 随时读取列表的实际元素个数。

回到入口，观察增强 for 的循环头。

~~~java
for (Dataset dataset : catalog.getDatasets()) {
    System.out.println(formatDataset(dataset));
}
~~~

Java 先对冒号右边求值一次，在返回的列表上取得迭代器。每轮先用 `hasNext()` 判断是否还有元素，有就用 `next()` 取出下一个引用，赋给左边的 `dataset`，然后执行循环体。第二轮取到 DEMO-002 时，`formatDataset` 读取它的六个字段。没有下一个元素时循环结束，空列表会直接跳过循环体。

### 快照保护哪一部分

假设目录里只有 A，此时调用 `getDatasets()`，得到 `[A]`。再往目录中添加 B，新读取的结果是 `[A, B]`，先前的快照仍是 `[A]`。尝试对快照调用 `clear()` 会抛出 `UnsupportedOperationException`。这两个现象分别说明快照固定了读取时的成员，调用方也无法通过它改动目录。

这里使用 `List.copyOf` 做浅拷贝。快照与内部列表都引用原来的 A；`Dataset` 的字段是不可变值，调用方只能通过 getter 读取。这样既保留了对象身份，也保护了记录内容。目录与数据集的这种组合使增加集合行为时可以沿用既有的单条记录模型。

### 测试如何发现错误

1. `DatasetTest` 继续检查六个字段、闰日、前导零等有效输入，以及缺失值的异常。`MainTest` 原有的格式测试仍用独立的输入逐字检查格式化结果。
2. `DatasetCatalogTest` 从空目录开始，先加 B 再加 A。每一步把 `size()` 和 `getDatasets()` 与独立预期比较。若实现按 ID 排序，数量仍正确，顺序断言却会失败。它还在有记录时添加 `null`、清空外部快照、向目录继续追加，分别验证失败后的状态和快照隔离。
3. `MainTest` 的入口用例保存原来的 `System.out`，用 `System.setOut` 暂时把标准输出指向测试创建的 `PrintStream`。这条流将文字按 UTF-8 编码，写入内存中的 `ByteArrayOutputStream`。调用真实的 `Main.main` 后，`finally` 恢复原流，再按相同的编码读回文字。逐行比较能发现首行声明遗漏、字段漏打、顺序错误和总数错误。`System.out` 是整个进程共享的，测试依次执行，避免相互干扰。

### 亲手验证

按 [README](../README.md) 的命令先编译产品再编译测试。`--release 21` 指定 Java 版本，`-encoding UTF-8` 指定源码编码，`-d` 指定字节码输出目录。运行测试时，`-cp out/main:out/test` 让 JVM 同时找到产品类与测试类。

可以在练习副本中删去 `Main.main` 打印模拟声明的那一行。重新编译后，三条记录和总数仍会显示，但 `MainTest` 会报告“入口输出与预期不符”。恢复声明，重新编译，再运行同一测试，结果应恢复通过。V0.0.2 报告记录了当时的实验结果。
