# Research Radar 科研雷达

Research Radar 是一个学习实证软件工程工具开发的 Java 项目。V0.0.2 在内存中建立一个数据集目录，按添加顺序展示三条模拟记录的详情，最后打印总数。样例来自源码，程序可以离线运行。

## 第一次运行

需要 JDK 21。打开终端，进入项目根目录，在同一窗口用 `java -version` 和 `javac -version` 确认运行器与编译器均为 21。以下命令适用于 macOS 和 Linux。

~~~sh
mkdir -p out/main out/test
javac --release 21 -encoding UTF-8 -d out/main \
  src/main/java/researchradar/model/*.java src/main/java/researchradar/Main.java
java -cp out/main researchradar.Main

javac --release 21 -encoding UTF-8 -cp out/main -d out/test \
  src/test/java/researchradar/model/*.java src/test/java/researchradar/MainTest.java
java -cp out/main:out/test researchradar.model.DatasetTest
java -cp out/main:out/test researchradar.model.DatasetCatalogTest
java -cp out/main:out/test researchradar.MainTest
~~~

`javac` 成功时通常没有输出。主程序第一行是 `Research Radar V0.0.2 | 模拟数据`，随后依次显示 DEMO-001 代码审查评论样本、DEMO-002 构建日志样本和 DEMO-003 缺陷报告样本。每条都有 ID、标题、描述、数据来源、发布日期和链接，最后一行是 `数据集总数：3`。程序退出后，内存目录随之释放。

每个测试入口成功时打印一行“通过”。失败时进程以非零状态退出，终端显示失败位置。测试使用显式检查，无需添加 `-ea`。

## 从哪里读起

| 文件 | 可以从中看到什么 |
| --- | --- |
| [Main.java](src/main/java/researchradar/Main.java) | 创建目录和三条模拟记录，遍历并复用单条格式化方法 |
| [DatasetCatalog.java](src/main/java/researchradar/model/DatasetCatalog.java) | 追加记录、读取只读快照和统计数量 |
| [Dataset.java](src/main/java/researchradar/model/Dataset.java) | 单条记录的六个字段、构造规则和读取方法 |
| [DatasetCatalogTest.java](src/test/java/researchradar/model/DatasetCatalogTest.java) | 检查添加顺序、数量、拒绝空引用和快照保护 |
| [MainTest.java](src/test/java/researchradar/MainTest.java) · [DatasetTest.java](src/test/java/researchradar/model/DatasetTest.java) | 检查实际控制台输出、单条展示和记录构造规则 |
| [学习笔记](docs/learning-notes.md) · [架构说明](docs/architecture.md) | 跟踪一条记录从构造到输出的全过程，理解集合选择和对象关系 |
| [V0.0.2 开发审阅报告](docs/reports/V0.0.2.md) | 完整产品及测试源码、复现命令和删除声明的回归验证 |
| [协作约定](AGENTS.md) · [版本记录](CHANGELOG.md) | 长期规范与各版交付范围 |

要修改样例，可以先改 `Main.main` 中第二条记录的标题，再重新编译并运行。`MainTest` 会提示实际演示内容已经改变。确认这是预期修改后，同步更新测试中对应的预期行，再编译运行测试。编译产物位于 Git 忽略的 `out/`。
