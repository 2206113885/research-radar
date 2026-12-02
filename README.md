# Research Radar 科研雷达

V0.0.5 新增 `--fetch-zenodo`。一次 GET 查询公开的软件工程数据集元数据，终端先显示 HTTP 状态，再显示服务端返回的完整 JSON。原有四种用法继续支持本地模拟目录、关键词筛选、保存与历史读取。

## 编译与运行

需要 JDK 21。以下命令适用于 macOS 或 Linux，在项目根目录执行。

~~~sh
java -version
javac -version
mkdir -p out/main out/test
javac --release 21 -encoding UTF-8 -d out/main \
  src/main/java/researchradar/model/*.java src/main/java/researchradar/filter/*.java \
  src/main/java/researchradar/store/*.java src/main/java/researchradar/*.java
java -cp out/main researchradar.Main
java -cp out/main researchradar.Main '  持续集成  '
~~~

无参数时按顺序显示三条模拟记录和六项详情。“持续集成”只命中 DEMO-002 的描述，匹配数为 1，目录总数为 3。关键词在标题和描述中按连续子串匹配，忽略英文大小写及关键词首尾空白。双字段同时命中仍只列一次。零命中会显示提示；空白参数或多个参数会显示用法。

## 查询一次 Zenodo

```sh
java -cp out/main researchradar.Main --fetch-zenodo
```

命令匿名访问 `https://zenodo.org/api/records`。参数 `q="software engineering"` 按短语检索，`type=dataset` 限定资源类型，`size=5` 只取第一页的至多五条。首行预期为 `HTTP 200`，后面是 UTF-8 正文。目录和历史只用于本地命令。请求参数的含义见 [Zenodo Records 文档](https://developers.zenodo.org/#records) 和 [搜索指南](https://help.zenodo.org/guides/search/)。

若电脑通过已配置的系统代理访问外网，可运行 `java -Djava.net.useSystemProxies=true -cp out/main researchradar.Main --fetch-zenodo`。本轮真实验证使用了这个启动选项。服务端拒绝、超时、连接失败或中断时，诊断写到标准错误，进程退出码为 1。可紧接着用 `echo $?` 查看退出码。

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
  src/test/java/researchradar/store/*.java src/test/java/researchradar/*.java
java -cp out/main:out/test researchradar.model.DatasetTest
java -cp out/main:out/test researchradar.model.DatasetCatalogTest
java -cp out/main:out/test researchradar.filter.DatasetFilterTest
java -cp out/main:out/test researchradar.MainTest
java -cp out/main:out/test researchradar.store.DatasetStoreTest
java -cp out/main:out/test researchradar.store.DatasetStoreLockTest
java -cp out/main:out/test researchradar.store.DatasetStoreLinkTest
java -cp out/main:out/test researchradar.ZenodoClientTest
~~~

八个纯 Java 测试入口使用显式断言，无需 `-ea`。联网测试在本机随机端口启动 JDK HttpServer，控制响应内容、状态及等待阶段。存储测试自动创建并清理临时目录，包含跨进程保存、坏文件保护、真实编码失败、同 JVM 竞争后的跨进程互斥和符号链接保护。

## 源码与学习材料

| 阅读位置 | 可跟踪的问题 |
| --- | --- |
| [Main.java](src/main/java/researchradar/Main.java) | 哪两个参数会触发文件操作？ |
| [ZenodoClient.java](src/main/java/researchradar/ZenodoClient.java) · [联网测试](src/test/java/researchradar/ZenodoClientTest.java) | 如何发送 GET 并验证服务端实际收到的请求？ |
| [Dataset.java](src/main/java/researchradar/model/Dataset.java) · [DatasetCatalog.java](src/main/java/researchradar/model/DatasetCatalog.java) | 怎样校验一条记录，又怎样判定两条记录指向同一业务对象？ |
| [DatasetStore.java](src/main/java/researchradar/store/DatasetStore.java) · [存储测试](src/test/java/researchradar/store/DatasetStoreTest.java) | 为什么在关闭 Writer 之后才替换文件？ |
| [DatasetFilter.java](src/main/java/researchradar/filter/DatasetFilter.java) · [筛选测试](src/test/java/researchradar/filter/DatasetFilterTest.java) | 如何保护输入顺序和结果列表？ |
| [学习笔记](docs/learning-notes.md) · [架构说明](docs/architecture.md) | 从首次发现、写盘到重新启动，各类分别承担什么职责？ |
| [V0.0.5 开发审阅报告](docs/reports/V0.0.5.md) · [V0.0.4 开发审阅报告](docs/reports/V0.0.4.md) · [修复复审报告](docs/reports/V0.0.4-fix.md) · [版本记录](CHANGELOG.md) · [协作约定](AGENTS.md) | 验收范围、实测证据和复现命令在哪里？ |
