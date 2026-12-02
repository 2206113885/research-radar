# V0.1.0 架构

## 一次扫描的执行顺序

1. `Main` 识别 `--scan-zenodo`，绑定默认历史路径，以一次 `Instant.now()` 构造 `ZenodoScanWindow`。该对象固定截止时刻并计算七天前的起点，请求、验收每条记录和报告都使用同一对边界。
2. `ZenodoScanCommand` 调用 `ZenodoClient.fetchRecent`。客户端编码短语及 `created` 范围，用同一套 Java 21 HTTP 传输读取一页。完整正文等待超时会取消请求，线程中断会恢复标志。非 2xx 在进入解析器前抛出异常。
3. `ZenodoDatasetParser` 用 Jackson 读取整份文档并验证 `hits.hits`。逐条通过校验的记录按原顺序进入 `List<Dataset>`，失败的记录进入带序号和原因的列表。两份列表以只读快照返回。
4. `DatasetFilter` 复用已有的 `Locale.ROOT` 和连续子串比较，在标题或描述中寻找 `software engineering`。保留输入顺序，也保留重复项供存储层统计。
5. `DatasetStore.mergeAndSave` 在原有锁的保护下加载历史，逐条调用 `DatasetCatalog.add`。只有首次加入的对象才进入本批新增清单。完整目录写入临时文件，关闭字符流后原子替换历史。返回的 `SaveResult` 提供新增清单、重复数和总数，`added()` 取清单长度。
6. 命令从同一个 `SaveResult` 打印新增数和新增详情。报告另外列出 HTTP 状态、UTC 边界、原始数、有效数、跳过原因及筛选数量。任一必须成功的环节抛出 `IOException` 时，入口得到退出码 1，原因进入标准错误。

## 类的职责

| 类 | 管理的内容 | 主要协作方 |
| --- | --- | --- |
| `Main` | 参数分派、模拟目录、本地命令、共享六字段显示格式 | 用户、扫描命令及存储 |
| `ZenodoScanCommand` | 先取完整页，再解析、筛选、保存，最后报告 | 客户端、解析器、筛选器和存储 |
| `ZenodoScanWindow` | 精确到毫秒的 UTC 截止时刻、回溯 168 小时的闭区间 | 客户端、解析器及报告 |
| `ZenodoClient` | Records 地址、时限、请求、完整响应和状态检查 | 原文命令及扫描命令 |
| `ZenodoDatasetParser` | 平台字段、类型与日期校验，单条错误和整页错误 | Jackson 和 Dataset |
| `Dataset` | 不可变的六字段及构造约束 | 解析器、模拟目录和历史读取 |
| `DatasetFilter` | 关键词及标题、描述的比较规则 | 本地模拟筛选和真实扫描 |
| `DatasetCatalog` | 来源与 ID 的精确身份、首次内容、插入顺序和快照 | 模拟目录及存储 |
| `DatasetStore` | 历史路径、JVM 共享保存许可、文件锁和安全替换 | 目录与调用命令 |

客户端与存储通过构造方法传给扫描命令。生产入口使用公开 HTTPS 和本机历史，测试用同一组类连接回环地址和临时文件。把传输、平台格式和持久化放在各自的类中，允许平台更换字段路径时只调整解析器及其测试。

## 从一条 Zenodo 命中到一个 Dataset

路径相对于 `hits.hits` 的一个元素。三个字符串字段的原文保留规则同样适用于引号、Unicode、换行及 HTML 标签。

| 输入路径或常量 | 处理规则 | 去向 |
| --- | --- | --- |
| `id` | JSON 正整数按十进制无损转换，非空白字符串按原文保留。拒绝小数与其他类型 | `Dataset.id` |
| `metadata.title` | 必填非空白字符串 | `Dataset.title` |
| `metadata.description` | 必填非空白字符串，HTML 作为文本保存 | `Dataset.description` |
| 固定来源 `Zenodo` | 所有通过该解析器的记录共用 | `Dataset.source` |
| `metadata.publication_date` | `LocalDate.parse` 要求有效、完整的 ISO 日历日期。年、年月和假闰日会跳过 | `Dataset.publicationDate` |
| `links.self_html` | 必填，须为带主机的绝对 HTTP(S) URI。保留响应中明确给出的页面地址 | `Dataset.link` |
| `metadata.resource_type.type` | 必填字符串且等于 `dataset` | 类型校验 |
| 顶层 `created` | 必须是带偏移的 ISO 日期时间，换算到 UTC 后核对闭区间 | 近期候选校验，不写入历史 |

字符串 `"002"` 保留前导零，数字 `101` 与字符串 `"101"` 都映射为身份中的 `101`。`links.self` 可以是 API 地址，缺少 `self_html` 时报告该字段缺失。缺失的发布日期和描述也各有诊断。两条来源与 ID 一致而内容不同的记录只保留首次内容。

**记录级错误。** 元素不是对象、类型不是 dataset、字段缺失或为 null、类型错误、日期或地址无效、创建时间越界时，跳过这一条。数组序号从 1 开始，每条记录报告第一个未满足的条件。保留其余合格项继续筛选。

**整页错误。** JSON 截断、尾随内容、重复键、缺少合法数组，或服务端超出本次请求的五条上限时，整次扫描失败。解析完成之前不会创建历史目录或打开锁文件。合法空数组会经过正常保存流程，首次成功保存为空时文件包含 `count=0`。

## 存储的并发边界

`DatasetCatalog` 用 `LinkedHashMap` 保存首次对象，私有身份类型逐字段比较来源和 ID。`DatasetStore` 在 JVM 内先以 `tryAcquire` 领取唯一保存许可，再打开同目录的固定锁文件并取得操作系统锁。整个“读历史、合并、写临时文件、替换”处于同一临界区。失败的竞争者在打开通道前返回，独立 JVM 仍受文件锁约束。只读操作可在原子替换前后读取一个完整快照。

历史仍使用 UTF-8 Properties 的 `count` 和六个有编号的字段。有效或悬空的最终路径符号链接均不能作为保存目标。读取与编码失败、历史损坏、锁冲突和替换失败都会返回错误。此机制面向遵守同一保存协议的写入者，要求本机文件系统支持同目录原子替换。每次成功扫描都完整读写历史，包括零命中和全重复的批次。

## 其他五种入口

无参数及单关键词从三条模拟数据开始。`--save-demo` 把模拟记录交给同一存储，`--list-saved` 恢复已保存的全部来源。`--fetch-zenodo` 沿用原有短语、类型和页大小，成功时原样输出正文。真实扫描和模拟保存在同一工作目录中共用历史，来源不同的同 ID 仍各自独立。

查询与排序的依据来自 [Zenodo 搜索指南](https://help.zenodo.org/guides/search/)、[Records API](https://developers.zenodo.org/#records) 及 [Zenodo RDM 排序配置](https://github.com/zenodo/zenodo-rdm/blob/master/invenio.cfg)。测试与线上记录见 [本版审阅报告](reports/V0.1.0.md)。
