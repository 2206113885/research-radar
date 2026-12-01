# Research Radar 科研雷达

V0.0.4 可以把三条离线模拟数据集保存到本机。再次启动时，目录按来源与 ID 识别已经发现的记录，并保留首次加入的内容。无参数演示和单关键词查询继续直接使用内置样例。

## 编译与运行

需要 JDK 21。以下命令适用于 macOS 或 Linux，在项目根目录执行。

~~~sh
java -version
javac -version
mkdir -p out/main out/test
javac --release 21 -encoding UTF-8 -d out/main \
  src/main/java/researchradar/model/*.java src/main/java/researchradar/filter/*.java \
  src/main/java/researchradar/store/*.java src/main/java/researchradar/Main.java
java -cp out/main researchradar.Main
java -cp out/main researchradar.Main '  持续集成  '
~~~

无参数时按顺序显示三条模拟记录和六项详情。“持续集成”只命中 DEMO-002 的描述，匹配数为 1，目录总数为 3。关键词在标题和描述中按连续子串匹配，忽略英文大小写及关键词首尾空白。双字段同时命中仍只列一次。零命中会显示提示；空白参数或多个参数会显示用法。

## 保存并重新打开

默认文件是**进程工作目录**下的 `data/datasets.properties`。在项目根目录直接运行保存命令会建立自己的本地历史。下面的体验命令把工作目录切换到新建的临时目录，便于独立复现首次发现。

~~~sh
classes="$PWD/out/main"
demo_dir=$(mktemp -d)
(
  cd "$demo_dir" || exit 1
  java -cp "$classes" researchradar.Main --list-saved
  java -cp "$classes" researchradar.Main --save-demo
  java -cp "$classes" researchradar.Main --save-demo
  java -cp "$classes" researchradar.Main --list-saved
)
~~~

| 操作 | 预期结果 |
| --- | --- |
| 在新目录列出历史 | 总数 0，读取不会创建文件 |
| 首次保存 | 新增 3，重复 0，保存后总数 3 |
| 再次保存 | 新增 0，重复 3，保存后总数 3 |
| 列出已有历史 | 依次显示 DEMO-001、DEMO-002、DEMO-003 的详情，总数 3 |

可以在 `$demo_dir/data/` 查看 UTF-8 历史文件。旁边的 `.lock` 用于协调本程序的写入者，保存过程中应保留。文件损坏或无法读写时，命令在标准错误上报告原因并以状态 1 退出。保存目标须为普通本地历史文件或尚未创建的文件，保存会拒绝有效和悬空的符号链接。文件系统须支持同目录原子替换。仓库忽略整个 `/data/` 和编译目录 `/out/`。

## 编译并运行全部测试

~~~sh
javac --release 21 -encoding UTF-8 -cp out/main -d out/test \
  src/test/java/researchradar/model/*.java src/test/java/researchradar/filter/*.java \
  src/test/java/researchradar/store/*.java src/test/java/researchradar/MainTest.java
java -cp out/main:out/test researchradar.model.DatasetTest
java -cp out/main:out/test researchradar.model.DatasetCatalogTest
java -cp out/main:out/test researchradar.filter.DatasetFilterTest
java -cp out/main:out/test researchradar.MainTest
java -cp out/main:out/test researchradar.store.DatasetStoreTest
java -cp out/main:out/test researchradar.store.DatasetStoreLockTest
java -cp out/main:out/test researchradar.store.DatasetStoreLinkTest
~~~

七个纯 Java 测试入口使用显式断言，无需 `-ea`。存储测试自动创建并清理临时目录，包含跨进程保存、坏文件保护、真实编码失败、同 JVM 竞争后的跨进程互斥和符号链接保护。

## 源码与学习材料

| 阅读位置 | 可跟踪的问题 |
| --- | --- |
| [Main.java](src/main/java/researchradar/Main.java) | 哪两个参数会触发文件操作？ |
| [Dataset.java](src/main/java/researchradar/model/Dataset.java) · [DatasetCatalog.java](src/main/java/researchradar/model/DatasetCatalog.java) | 怎样校验一条记录，又怎样判定两条记录指向同一业务对象？ |
| [DatasetStore.java](src/main/java/researchradar/store/DatasetStore.java) · [存储测试](src/test/java/researchradar/store/DatasetStoreTest.java) | 为什么在关闭 Writer 之后才替换文件？ |
| [DatasetFilter.java](src/main/java/researchradar/filter/DatasetFilter.java) · [筛选测试](src/test/java/researchradar/filter/DatasetFilterTest.java) | 如何保护输入顺序和结果列表？ |
| [学习笔记](docs/learning-notes.md) · [架构说明](docs/architecture.md) | 从首次发现、写盘到重新启动，各类分别承担什么职责？ |
| [V0.0.4 开发审阅报告](docs/reports/V0.0.4.md) · [修复复审报告](docs/reports/V0.0.4-fix.md) · [版本记录](CHANGELOG.md) · [协作约定](AGENTS.md) | 验收范围、实测证据和复现命令在哪里？ |
