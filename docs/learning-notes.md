# V0.0.2 学习笔记

## 跟着第二条记录走一遍

先看 [Main.java](../src/main/java/researchradar/Main.java) 里构造 DEMO-002 的地方。`new Dataset(...)` 先构造一条完整的记录，`catalog.add(...)` 再接收它的引用。两次调用结束后，这条记录已经排在 DEMO-001 后面。此时目录的 `size()` 是 2。记录有哪些字段由 `Dataset` 决定，排在第几位由目录的添加顺序决定。

## 一行字段声明里的三个选择

~~~java
private final List<Dataset> datasets = new ArrayList<>();
~~~

- `List<Dataset>` 是带有类型参数的有序列表。尖括号告诉编译器这里的元素类型是 `Dataset`。例如，尝试添加字符串会在编译时出错，取出元素可以直接当作 `Dataset` 使用。`null` 能赋给引用类型，因此需要在 `add` 中单独检查。
- `List` 是接口，定义 `add`、`size` 和按顺序遍历等操作。`ArrayList` 是用可增长数组实现这些操作的具体类。左边的接口表达目录需要哪些能力，右边的 `new` 创建真正存放引用的对象；`<>` 让编译器从左侧推断元素类型。
- `private` 把字段访问限制在目录内部，`final` 保证字段始终引用同一个列表。列表的内容仍可通过 `add` 增长，每个目录实例都有自己的这份状态。

## 从添加到遍历

跟进 [DatasetCatalog.java](../src/main/java/researchradar/model/DatasetCatalog.java)。`Objects.requireNonNull` 返回传入的非空引用，随后 `datasets.add` 将引用放到列表末尾。如果输入是 `null`，参数求值就会抛出异常，列表仍保持原样。`size()` 随时读取列表的实际元素个数。

回到入口，观察增强 for 的循环头。

~~~java
for (Dataset dataset : catalog.getDatasets()) {
    System.out.println(formatDataset(dataset));
}
~~~

Java 先对冒号右边求值一次，在返回的列表上取得迭代器。每轮先用 `hasNext()` 判断是否还有元素，有就用 `next()` 取出下一个引用，赋给左边的 `dataset`，然后执行循环体。第二轮取到 DEMO-002 时，`formatDataset` 读取它的六个字段。没有下一个元素时循环结束，空列表会直接跳过循环体。

## 快照保护哪一部分

假设目录里只有 A，此时调用 `getDatasets()`，得到 `[A]`。再往目录中添加 B，新读取的结果是 `[A, B]`，先前的快照仍是 `[A]`。尝试对快照调用 `clear()` 会抛出 `UnsupportedOperationException`。这两个现象分别说明快照固定了读取时的成员，调用方也无法通过它改动目录。

这里使用 `List.copyOf` 做浅拷贝。快照与内部列表都引用原来的 A；`Dataset` 的字段是不可变值，调用方只能通过 getter 读取。这样既保留了对象身份，也保护了记录内容。目录与数据集的这种组合使增加集合行为时可以沿用既有的单条记录模型。

## 测试如何发现错误

1. `DatasetTest` 继续检查六个字段、闰日、前导零等有效输入，以及缺失值的异常。`MainTest` 原有的格式测试仍用独立的输入逐字检查格式化结果。
2. `DatasetCatalogTest` 从空目录开始，先加 B 再加 A。每一步把 `size()` 和 `getDatasets()` 与独立预期比较。若实现按 ID 排序，数量仍正确，顺序断言却会失败。它还在有记录时添加 `null`、清空外部快照、向目录继续追加，分别验证失败后的状态和快照隔离。
3. `MainTest` 的入口用例保存原来的 `System.out`，用 `System.setOut` 暂时把标准输出指向测试创建的 `PrintStream`。这条流将文字按 UTF-8 编码，写入内存中的 `ByteArrayOutputStream`。调用真实的 `Main.main` 后，`finally` 恢复原流，再按相同的编码读回文字。逐行比较能发现首行声明遗漏、字段漏打、顺序错误和总数错误。`System.out` 是整个进程共享的，测试依次执行，避免相互干扰。

## 亲手验证

按 [README](../README.md) 的命令先编译产品再编译测试。`--release 21` 指定 Java 版本，`-encoding UTF-8` 指定源码编码，`-d` 指定字节码输出目录。运行测试时，`-cp out/main:out/test` 让 JVM 同时找到产品类与测试类。

可以在练习副本中删去 `Main.main` 打印模拟声明的那一行。重新编译后，三条记录和总数仍会显示，但 `MainTest` 会报告“入口输出与预期不符”。恢复声明，重新编译，再运行同一测试，结果应恢复通过。报告中记录了本轮实际执行这次实验的结果。
