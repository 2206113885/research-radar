# Research Radar 科研雷达

V0.1.0 可以把一次 Zenodo 扫描的结果留到下次运行。程序查询过去七天创建的软件工程数据集，检查标题与描述，把首次命中的记录写入本机历史，并在终端列出本次新增的六项详情。

## 第一次运行

准备 JDK 21，在项目根目录执行以下命令。首次构建需要访问 Maven Central，Wrapper 会下载指定的 Maven、依赖和插件。Windows 使用 `mvnw.cmd` 代替 `./mvnw`。

~~~sh
java -version
javac -version
./mvnw -v
./mvnw clean package
java -jar target/research-radar-0.1.0-all.jar --scan-zenodo
java -jar target/research-radar-0.1.0-all.jar --list-saved
~~~

扫描匿名访问 Zenodo，读取元数据。报告先给出 UTC 时间窗口与计数，再逐条打印新增数据集的 ID、标题、描述、来源、发布日期和页面链接。第二次扫描同一批记录时，已保存的身份计入重复数。需要使用系统代理的环境可以在 `-jar` 前加入 `-Djava.net.useSystemProxies=true`。

## 六种命令

以下参数接在 `java -jar target/research-radar-0.1.0-all.jar` 后面。

| 参数 | 作用 |
| --- | --- |
| 无参数 | 按顺序展示三条本地模拟记录 |
| `'  持续集成  '` | 在模拟记录的标题、描述中查找关键词，示例命中 DEMO-002 |
| `--save-demo` | 将三个模拟对象并入本地历史 |
| `--list-saved` | 从磁盘读取历史，按首次加入顺序展示 |
| `--fetch-zenodo` | 执行 V0.0.5 的短语和类型查询，打印 HTTP 状态与原始正文 |
| `--scan-zenodo` | 执行带创建时间窗口的查询、筛选、去重、保存和新发现报告 |

单个空白参数或多个参数会打印用法。无匹配的本地关键词会显示匹配数 0。原文命令和四种本地用法的行为由原有回归测试覆盖。

## 扫描选取哪些记录

- **平台候选。** `q` 中的双引号要求匹配短语 `"software engineering"`，`AND created:[起点 TO 终点]` 限定创建时间。终点取启动时刻的 UTC 毫秒值，起点回溯 168 小时，包含两端。`type=dataset&size=5&sort=mostrecent&page=1` 只取按创建时间降序的第一页。Zenodo 的运行配置将 `mostrecent` 映射到 `-created`。[搜索指南](https://help.zenodo.org/guides/search/) · [Records API](https://developers.zenodo.org/#records) · [Zenodo 排序配置](https://github.com/zenodo/zenodo-rdm/blob/master/invenio.cfg)
- **字段转换。** 从 `hits.hits` 逐条读取。模型需要完整的 ID、标题、描述、发布日期及页面链接，来源固定为 Zenodo。`created` 只用于核对候选窗口，`metadata.publication_date` 才写入发布日期。描述保留原始 HTML、换行和 Unicode。跳过项按页内序号列出原因。[映射规则和字段表](docs/architecture.md)
- **本地相关性。** `DatasetFilter` 在标题和描述原文中忽略大小写查找连续短语。平台可以命中其他索引字段，HTML 标签也可能打断短语，所以平台候选数和本地命中数会有差异。命中是字面规则的结果，主题相关性仍需研究者判断。
- **历史与报告。** 在同一次保存中按“来源原文 + ID 原文”判重，保留首次写入的内容和顺序。报告中有三组可核对的数量关系。原始数等于有效数加跳过数，有效数等于筛选命中数加筛选排除数，命中数等于新增数加重复数。保存后的历史总数还包括以前已存的记录和模拟记录。

合法空页报告原始数 0。全页字段不合格会报告正数的原始条数和逐条跳过原因。网络失败、非 2xx、整页 JSON 或结构错误、历史损坏和保存失败均以状态 1 退出，原因写到标准错误。成功报告在安全保存返回后才打印。

## 历史文件放在哪里

默认历史是**启动 JVM 时所在目录**下的 `data/datasets.properties`。与旧版本共用 UTF-8 六字段 Properties，原有来源与 ID 可直接参与去重。首次列出空历史只读。首次成功保存（包括空批次）会创建文件。要保留自己的扫描历史，每次从同一工作目录启动。

想单独体验首次和重复保存，可以在项目根目录执行这组命令。先确认启动器显示 Java 21。如果系统按目录切换版本，可以把 `java_bin` 设为 JDK 21 中 `bin/java` 的绝对路径。

~~~sh
java_bin=$(command -v java)
"$java_bin" -version
jar_path="$PWD/target/research-radar-0.1.0-all.jar"
demo_dir=$(mktemp -d)
(
  cd "$demo_dir" || exit 1
  "$java_bin" -jar "$jar_path" --save-demo
  "$java_bin" -jar "$jar_path" --save-demo
  "$java_bin" -jar "$jar_path" --list-saved
)
~~~

两次保存的新增数依次为 3、0，历史总数均为 3。保存依赖相邻的 `.lock` 文件和同目录原子替换。保存时应保留锁文件。有效或悬空的历史文件符号链接都会拒绝写入。默认历史、锁文件、`target/` 和旧编译目录 `out/` 均由 Git 忽略。

## 构建、测试和两个 JAR

| 命令 | 可观察的结果 |
| --- | --- |
| `./mvnw -v` | 显示 Wrapper 选用的 Maven 3.9.11、JDK 和平台 |
| `./mvnw compile` | 用 `--release 21`、UTF-8、`-Xlint:all -Werror` 编译到 `target/classes` |
| `./mvnw test` | Surefire 执行 JUnit。结果在 `target/surefire-reports/` |
| `./mvnw clean package` | 清理构建目录，重新编译、执行全部测试并打包 |

`target/research-radar-0.1.0.jar` 是普通 JAR，包含项目类，作为库或用类路径启动时需要另外提供运行依赖。`target/research-radar-0.1.0-all.jar` 是供用户运行的 JAR，包含入口清单以及 Jackson 的 databind、core、annotations。JUnit 仅用于测试。构建坐标、版本与插件都写在 [pom.xml](pom.xml)。

本版在 JDK 21 上执行了 67 个 JUnit 用例，其中 8 个入口各自运行一整组旧断言，45 个解析用例和 14 个扫描集成用例包含参数化输入。测试使用固定 JSON、随机回环端口、临时文件和独立 JVM。依赖已经缓存时可用 `./mvnw -o test` 复跑。

## 代码与教学材料

- 沿命令跟踪一次真实扫描。[入口](src/main/java/researchradar/Main.java) · [扫描命令](src/main/java/researchradar/ZenodoScanCommand.java) · [HTTP 客户端](src/main/java/researchradar/ZenodoClient.java) · [JSON 解析器](src/main/java/researchradar/ZenodoDatasetParser.java)
- 修改规则、预测重复扫描的结果，或学习如何区分单元测试与集成测试。[架构说明](docs/architecture.md) · [中文学习笔记](docs/learning-notes.md) · [固定响应](src/test/resources/zenodo/recent-page.json)
- 查阅真实日期范围、发现记录、测试与打包证据。[V0.1.0 开发审阅报告](docs/reports/V0.1.0.md) · [V0.0.5 报告](docs/reports/V0.0.5.md) · [版本记录](CHANGELOG.md) · [协作约定](AGENTS.md)

本版覆盖一个来源、一条短语和一页候选。创建时间用于发现近期开立的 Zenodo 记录，首次公开时间、同一 DOI 的跨记录关系与重大版本变化仍需另行核验。
