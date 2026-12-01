# Research Radar 科研雷达

V0.0.3 支持从命令行按一个关键词查看数据集。目录包含代码审查评论、构建日志和缺陷报告三条模拟记录，全部来自本地源码。程序可以离线运行。

## 编译与体验

需要 JDK 21。在项目根目录执行以下命令（macOS 或 Linux），先确认运行器和编译器版本，再编译四个产品类。

~~~sh
java -version
javac -version
mkdir -p out/main out/test
javac --release 21 -encoding UTF-8 -d out/main \
  src/main/java/researchradar/model/*.java src/main/java/researchradar/filter/*.java \
  src/main/java/researchradar/Main.java
java -cp out/main researchradar.Main
java -cp out/main researchradar.Main '  持续集成  '
~~~

第一条运行命令按原顺序展示三条模拟记录的六项详情和总数。第二条命令去掉关键词两端空格，在 DEMO-002 的描述中找到“持续集成”，因此只展示“构建日志样本”，匹配数量为 1，目录总数为 3。

| 主类名后输入 | 会看到什么 |
| --- | --- |
| `样本` | 三个标题都含有这两个字，按添加顺序展示三条 |
| `海洋` | 显示“没有匹配的数据集。”、匹配数量 0 和总数 3 |
| `'   '` 或 `代码 审查` | 只有用法说明，随后退出 |

筛选范围是标题和描述。中文按连续文字匹配，英文忽略大小写。三个样例的这两个字段都是中文，英文命中示例见筛选器测试。带内部空格的关键词要加引号，例如 `'code review'`，中间的空格也参与匹配。

## 编译并运行测试

~~~sh
javac --release 21 -encoding UTF-8 -cp out/main -d out/test \
  src/test/java/researchradar/model/*.java src/test/java/researchradar/filter/*.java \
  src/test/java/researchradar/MainTest.java
java -cp out/main:out/test researchradar.model.DatasetTest
java -cp out/main:out/test researchradar.model.DatasetCatalogTest
java -cp out/main:out/test researchradar.filter.DatasetFilterTest
java -cp out/main:out/test researchradar.MainTest
~~~

四个入口分别检查记录字段、目录快照、关键词规则及完整控制台输出。成功时各打印一行“通过”，断言失败会抛出 `AssertionError`，无需添加 `-ea`。编译产物放在 Git 忽略的 `out/`。

## 从哪里读起

| 文件 | 阅读重点 |
| --- | --- |
| [Main.java](src/main/java/researchradar/Main.java) | 读取启动参数，建立目录，展示全部或命中记录 |
| [Dataset.java](src/main/java/researchradar/model/Dataset.java) · [DatasetCatalog.java](src/main/java/researchradar/model/DatasetCatalog.java) | 单条不可变记录和保存添加顺序的内存目录 |
| [DatasetFilter.java](src/main/java/researchradar/filter/DatasetFilter.java) · [DatasetFilterTest.java](src/test/java/researchradar/filter/DatasetFilterTest.java) | 跟踪一次匹配，观察大小写、顺序和输入保护测试 |
| [学习笔记](docs/learning-notes.md) · [架构说明](docs/architecture.md) | 从命令行到结果列表的执行过程与职责划分 |
| [V0.0.3 开发审阅报告](docs/reports/V0.0.3.md) | 完整产品与测试源码、复现命令、实测输出 |
| [协作约定](AGENTS.md) · [版本记录](CHANGELOG.md) | 项目规范与逐版变更 |

练习时可以在本地副本的 `Main.createDemoCatalog` 中给一条描述加上英文短语，然后重新编译产品并用大写关键词查询。入口测试逐行核对三条原始样例，修改样例也会改变它的预期输出。
