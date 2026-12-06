# Research Radar 科研雷达

## V0.4.10.1 科研调查工作空间

从「科研资源库」打开论文、数据集或仓库。调查页面按概览、关联研究、全文或数据分析、评价与研究计划分阶段展示。切换阶段和刷新时，当前对象、固定观察、报告及任务通过地址恢复。点击报告中的证据编号可展开实际发送的内容，有可定位的历史时可以打开原登记记录。

打开 EDA 后可以直接用该报告准备评价。工作台按登记文件查原清单，依据平台字段匹配元数据，推荐有明确对应关系的论文证据。核对后自主选择。Hugging Face 的固定观察能查询对应提交的清单。GitHub 旧观察缺少提交 SHA 时，可查既有报告，也可以回到当前仓库获取新的清单。

使用关系模型 11，并确认数据库环境变量指向预期库后，在项目工作目录启动。

```sh
java -jar target/research-radar-0.4.10.1-web.jar
# 已获批准启用本机写入时才追加下面的参数。
java -jar target/research-radar-0.4.10.1-web.jar --radar.web.scan-enabled=true
```

默认访问 `http://127.0.0.1:8080/`。在「任务中心」可以查看自主扫描及本浏览器接纳的调查任务。抓取、分析和推理由用户主动发起。旧路由仍可直接访问。 [问题修复记录](docs/reports/V0.4.10.1-product-audit.md) · [工作流和截图](docs/reports/V0.4.10.1-workflow-review.md) · [开发报告](docs/reports/V0.4.10.1.md)

Research Radar 在本机工作台跟踪 Zenodo 与 DataCite 数据集、arXiv 预印本，以及 GitHub 和 Hugging Face 上的科研资源。数据集扫描生成跨轮简报；论文可按具体版本读取 PDF 和逐页证据；仓库保留每次观察的元数据与查询依据。

## 使用「我的科研」

在模型 11 的本机工作台，打开论文、数据集或科研资源详情，按需收藏基础身份、指定版本或证据报告，也可直接加入多个项目。进行编辑时，启动 Web JAR 需追加 `--radar.web.scan-enabled=true`。

- 「收藏」可按资料类型、来源、标签、收藏日期和关键词筛选。日期按 UTC 解释，指定版本链接始终指向同一业务键。
- 「科研项目」保存目标、研究者自定状态、关联资料、笔记和验证事项。从原始资料点「加入项目」即可建立链接。
- 从「科研机会」的原始评价报告点「保存研究机会」，可以编辑个人标题、判断和计划。研究状态与变更原因保存在个人记录里，原评价可独立回查。
- 「笔记」可新建独立记录，也可从收藏、项目或选题详情添加。验证事项可勾记完成。个人 Markdown 在本机显示。
- 项目和个人研究机会支持 Markdown 与 JSON 导出。导出涵盖个人内容、资料身份及报告引用。 [V0.4.9.1 开发与验收报告](docs/reports/V0.4.9.1.md)

## 使用自主扫描控制台

模型 10 中，打开工作台的「自主扫描」。勾选 Zenodo、DataCite、arXiv、GitHub、Hugging Face 中的任意来源，选择最近 24 小时、7 天、30 天，或输入本地日期和时区。日期包含首尾整天。当天还未结束时，可用时间预设或输入过去的精确 UTC 终点。预览显示实际 UTC 闭区间，单次最多 90×24 小时。

点击「预览扫描策略」，核对词表、平台时间字段、查询数和每查询页数上限。点击「主动开始扫描」后，来源依次运行并独立记录执行结果。来源列表显示新增、重复和变化的身份明细，数据集来源可沿旧运行编号打开简报。对失败或有限覆盖的来源，可点击「补采此来源」回填窗口和来源，缩小区间后再次预览并主动确认。范围历史记录已执行的查询及其限制，预览不会发出平台请求。

```sh
java -jar target/research-radar-0.4.10.1-web.jar --radar.web.scan-enabled=true
java -jar target/research-radar-0.4.10.1-all.jar --scan-console --preview --sources ZENODO,DATACITE --days 7
java -jar target/research-radar-0.4.10.1-all.jar --scan-console --execute --sources DATACITE \
  --start 2026-11-25T00:00:00.000Z --end 2026-12-01T23:59:59.999Z
```

CLI 的 `--start` 和 `--end` 也可传日期，并同时指定 `--zone Asia/Shanghai`。本轮只采集元数据。工作台启动后等待用户操作，独立旧扫描命令与可选的本机批处理继续可用。发现后可自行选择详情中的分析操作。

- Zenodo 与 DataCite 分别依据仓储记录与 DOI 记录的创建时间，继续使用 `config/keywords.txt`。
- arXiv 依据首次提交时间，使用 `config/paper-keywords.txt`，按分钟请求后在本地复核精确边界。
- GitHub 对新仓库创建与既有仓库最新推送分别检索，使用 `config/github-keywords.txt`。推送时间只表示一次平台推送线索。
- Hugging Face 用 `config/huggingface-keywords.txt` 检索当前公开仓库，再用创建和最新修改时间做本地筛选。历史修改事件不可从列表回补，因此标记有限覆盖。

缺少自定义文件时采用各自内置词表，预览与随后接纳的任务使用同一份词表。旧双源入口仍要求两个来源都通过采集后一次提交。统一任务的来源结果独立，进程中断后的在途结果可凭原运行编号核对，未执行来源可手动补采。 [V0.4.9 开发与验收报告](docs/reports/V0.4.9.md)

## 评价科研价值与生成研究机会

工作台的「科研机会」支持 PostgreSQL 模型 9 至 11。先在隔离数据库完成升级验证。正式库的备份、恢复与启用须经项目作者确认。

1. 在数据集候选或科研资源详情点击「评价科研价值」，选择一个元数据版本。额外勾选已有的关联、具体版本论文摘要、论文分析、清单、Dataset Viewer、本地 EDA 或文献查询中的单个条目。
2. 选择已连接的模型，打开「预览待发送证据」。检查接收方、模型、数据版本、统计范围、SHA-256、许可与实际输入。确认后只发起一次推理。论文分析、连接测试与科研评价共用一个活跃推理位置。
3. 在「科研评价历史」查看资源分类、七项价值维度和潜在选题。展开每项 RQ 核对文件字段、缺失字段、分析单位和证据编号。报告可按方向、类型和可行性筛选，并导出 JSON 或 Markdown。

本地 EDA 的新报告增加 LIST 元素总数、空数组、长度分布与标识的组大小分布。模型证据只读取结构和白名单聚合，原始行及高频值留在本机。证据不足时报告可保留零项选题。结构校验能核对编号、字段和填写在事实字段中的精确统计，研究设计及新颖性需人工复核。[V0.4.8 开发与复现报告](docs/reports/V0.4.8.md)

## 检查数据集结构与统计

数据集候选及科研资源详情中的「数据分析」区域适用于 PostgreSQL 模型 8 至 11。用 `java -jar target/research-radar-0.4.10.1-web.jar --radar.web.scan-enabled=true` 启动后可以创建清单、登记文件及运行分析。已保存的报告可以在只读模式查阅。

1. 主动查询文件清单。Zenodo 按具体记录 DOI，GitHub 按数字仓库 ID 和选定的 commit，Hugging Face 按入库 revision 或查询时确认的 commit。查看清单的版本、校验值、覆盖限制和原始响应。
2. Hub 数据集可以另查 Dataset Viewer 并选择 Config 与 Split。其大小、字段和预计算统计由平台提供。工作台会标明 Viewer 结果缺少原仓库 revision 绑定。
3. GitHub 清单上的「获取此文件」只获取选定的普通数据 blob。遇到 LFS 指针时可以手工获取实际数据。Zenodo、Hub 与 DataCite 使用受控导入。在启动目录运行以下命令，放入受许可的 CSV、JSONL、JSON 对象数组或 Parquet，然后刷新导入列表。

   ~~~sh
   umask 077
   mkdir -p private/datasets/import
   chmod 700 private/datasets private/datasets/import
   ~~~

4. 登记文件后核对字节数、版本、SHA-256 与平台校验。在文件详情点击「启动 EDA」。报告保存实际分析范围、字段、缺失、去重、类别、文本和数值统计。可按历史时间重开并导出 JSON 或 Markdown。

每次只处理一个至多 100 MiB 的文件。100,000 行以内按完整文件报告，超出时使用顺序前缀。受解析、字段数、时间或内存限制时报告失败。原始数据存于 `private/datasets/cache`，备份时将数据库与对应缓存一起保存。[V0.4.7 开发、复现与启用报告](docs/reports/V0.4.7.md)

## 在详情中核对科研资源关联

在论文版本、数据集候选或科研资源详情打开「关联科研资源」。以 `--radar.web.scan-enabled=true` 启动后，「查找关联」从本地已有的摘要、描述、快照和物理页读取标识。「核验关联」优先核对本机身份，必要时可查相应的官方元数据。打开「查看原始证据」可复查字段、原文、快照、页号或 PDF 哈希。旧式和新版 arXiv 编号均可使用。无版本编号打开对应论文的版本列表。

「查询官方补充元数据」按当前详情的精确身份请求平台。DataCite 的 RelatedIdentifier 保留关系方向，arXiv 的具体版本可以提供作者在备注中明确标出的代码或数据集地址，GitHub 可读取公开 README，Hub 可补查卡片元数据。规范化后的标识可导航到官方入口。点击「相关文献」可用 Crossref 查询题名、关键词或 DOI，每次搜索最多返回十个候选，精确 DOI 结果可同时展示平台登记的参考文献。查询条件、请求与结果保存于本机。

关联可在关系模型 7 和 8 上运行。[V0.4.6 开发与启用指南](docs/reports/V0.4.6.md)

## 在科研资源页发现 GitHub 仓库和 Hugging Face 数据集

打开工作台的「科研资源」，可以按来源、仓库路径、描述或标签检索，按平台创建或修改时间翻页。点击仓库路径可查看原始入口、许可证、访问状态、每次观察的命中依据和元数据快照。近期推送或 SHA 变化需要查阅文件差异才能判断是否更新了研究材料。[开发与验收报告](docs/reports/V0.4.5.md)

以下命令假定已配置本机 `RADAR_DB_*` 环境。资源扫描支持模型 6 至 8。

~~~sh
java -jar target/research-radar-0.4.7-all.jar --scan-github
java -jar target/research-radar-0.4.7-all.jar --scan-huggingface
java -jar target/research-radar-0.4.7-web.jar --radar.web.scan-enabled=true
~~~

默认匿名采集最近 168 小时内的公开资源。可选的 `RADAR_GITHUB_TOKEN` 与 `RADAR_HF_TOKEN` 由后端按平台读取。工作目录下的 `config/github-keywords.txt` 最多六个短语，`config/huggingface-keywords.txt` 最多八项，每行一项。Hub 词表支持平台检索词或 `tag:software-engineering` 形式的标签。修改文件后下一轮生效。GitHub 默认排除 Fork，衍生材料可能漏检；Hub 排除 gated、私有及已禁用的数据集。两个命令只请求列表元数据。[GitHub 默认词表](src/main/resources/researchradar/github-keywords.txt) · [Hub 默认词表](src/main/resources/researchradar/huggingface-keywords.txt)

## 选择服务商并分析一篇论文

工作台启动后默认使用 ChatGPT 会员。也可以在「AI 模型」切换到使用自己密钥的云端 API（BYOK），或连接已经运行的 Ollama、vLLM 服务。每次获取目录和每次推理都由用户发起。

| 服务商 | 凭据由谁管理 | 用量来源 |
| --- | --- | --- |
| ChatGPT | 系统浏览器完成 OAuth，后端恢复已有会话 | 当前 ChatGPT 套餐 |
| OpenAI API | 启动 Web JAR 的环境变量 `RADAR_OPENAI_API_KEY` | OpenAI API 组织额度，可含已领取且可用的 Pro API credits |
| DeepSeek API | 启动 Web JAR 的环境变量 `RADAR_DEEPSEEK_API_KEY` | DeepSeek API 账户额度 |
| Ollama | 后端 `RADAR_OLLAMA_BASE_URL`，默认 `http://127.0.0.1:11434/v1/`，无需密钥 | 运行模型的机器 |
| vLLM | 后端 `RADAR_VLLM_BASE_URL`，默认 `http://127.0.0.1:8000/v1/`，可选 `RADAR_VLLM_API_KEY` | 自建服务的计算资源 |

**使用 API Key。** 在本机终端为需要的服务设置对应变量，再从该终端启动工作台。例如，zsh 用户可用以下命令在隐藏输入提示中键入 OpenAI API Key。使用 DeepSeek 时将两行中的变量名改为 `RADAR_DEEPSEEK_API_KEY`。只使用会员的用户可跳过配置。

~~~zsh
read -rs 'RADAR_OPENAI_API_KEY?OpenAI API Key（输入隐藏）'
export RADAR_OPENAI_API_KEY
~~~

选择服务商后，点击「获取账户模型目录」验证配置，再选模型。「测试连接」经确认后消耗该服务商用量。目录有权列出的型号仍需支持文本 Responses 才能完成分析。更换密钥时重启 Web JAR 并重新获取目录。页面会显示配置状态、模型和最近一次相关测试的结果，余额请在相应厂商账户中核对。[多厂商接口与验收报告](docs/reports/V0.4.4.2.md)

### 使用本地推理

在「AI 模型」选 Ollama 或 vLLM，核对回环地址，点击「获取账户模型目录」，再选服务实际返回的模型。目录为空时仍会显示服务已连接。点击「测试连接」并确认会触发一次生成，服务可能在此时加载权重。论文页可选择摘要、指定页范围或完整正文。确认框显示具体接收方，历史与 Markdown 保留所选服务、输入指纹和实际用量。

Ollama 的云模型也可以经回环服务调用。要验证纯本地推理，请自行让 **Ollama 服务进程** 以 `OLLAMA_NO_CLOUD=1` 运行，重启后在日志中核对 `Ollama cloud disabled: true`，并检查本地模型权重。仅在启动 Research Radar 的终端设置该变量不会改变已运行的 Ollama。M3 Max、36 GiB 统一内存的机器可以从小模型试起，例如作者决定下载时可执行 `ollama pull qwen3:4b`。官方目录标注该权重约 2.5 GB，运行时还要为上下文和临时缓冲区分配内存。[Ollama local-only 设置](https://docs.ollama.com/faq) · [示例模型规格](https://ollama.com/library/qwen3:4b)

Linux GPU 上的 vLLM 服务、SSH 本地转发与可选密钥配置示例见学习笔记。工作台只连接后端指定的 IPv4 回环端口，服务端或隧道可以将材料送往另一台机器。使用本机权重执行不消耗 ChatGPT 套餐或云端 API 额度。[部署与连接教学](docs/learning-notes.md#v0443--在本机或自建-gpu-上执行一次论文分析) · [本轮实测与兼容边界](docs/reports/V0.4.4.3.md)

### 默认的 ChatGPT 会员流程

在模型 5 的隔离数据库与对应 PDF 缓存目录中启动 Web JAR，启用 `--radar.web.scan-enabled=true`。模型 4 可以继续查阅全文。正式库升级需要先备份、恢复演练和作者确认。连接测试、摘要与全文的实际请求及终态见[版本报告](docs/reports/V0.4.4.1.md)。

1. 打开「AI 模型」，点击 **Continue with ChatGPT**。在系统浏览器选择 ChatGPT 账户和工作区，并检查授权范围。回到工作台，确认出现「已获会员推理权限」。
2. 点击「获取账户模型目录」，选择模型。点击「测试连接」会先请求确认，再发送一条简短消息。适用额度由账户、套餐与工作区决定，可在 [ChatGPT 用量设置](https://chatgpt.com/settings/usage) 管理。
3. 打开论文雷达中所需的具体版本。摘要可直接分析。全文需先完成「获取全文」并通过缓存核验。可选全部页或明确的起止页，确认框列出账户连接编号、版本、数据范围、模型及用量来源。
4. 在「历史分析」打开报告，核对输入指纹、原文引述与物理页。查看完整 PDF 来判断引文对结论的支持程度。页面与 Markdown 均统计作者事实、匹配的作者引文、全部未核实引文及未知项。点击「导出 Markdown」下载这一次的结果。分析列表按版本保留每次提交。
5. 「退出登录」尝试结束远端可续期会话并清除本地令牌，保留该注册供下次登录。「解除本地连接」同时清除注册映射。远端撤销未确认时可在 ChatGPT 设置内管理连接。

会员 OAuth 凭据由后端写入系统用户目录下的 `.research-radar-chatgpt`，目录权限 0700，连接文件 0600。该目录与 PostgreSQL 数据、PDF 备份分开。浏览器和桌面系统须支持打开外部登录页面，本机凭据存储需要 POSIX 文件权限和原子替换。

## 第一次运行

准备 JDK 21、Node.js 26 LTS 和 npm 11，在项目根目录构建并启动工作台。Maven Wrapper 下载指定的 Maven、依赖和插件，npm 从 registry 按锁文件安装。Windows 使用 `mvnw.cmd` 代替 `./mvnw`。

~~~sh
java -version
javac -version
./mvnw -v
./mvnw clean package
java -jar target/research-radar-0.4.7-web.jar
~~~

打开 [本机科研工作台](http://127.0.0.1:8080/)。配置页可直接查看；科研统计和历史需要已初始化并导入数据的项目库。首次准备时可使用仓库内的公开合成历史，步骤见下文“在本机迁移一份历史”。

如要使用既有 JSON 扫描，在单独的终端执行以下命令。这会访问真实科研平台。

~~~sh
java -jar target/research-radar-0.4.7-all.jar --scan-sources
java -jar target/research-radar-0.4.7-all.jar --list-candidates
~~~

第一次扫描会在启动目录的 `data/history-v2.json` 建立历史。列表命令可离线重读。要先观察相同查询的分组和覆盖情况，可运行只读的 `--scan-sources-preview`。若环境需要系统代理，在 `-jar` 前加 `-Djava.net.useSystemProxies=true`。要体验 Zenodo 保存流程，可在隔离目录运行 `--scan-zenodo`，再用 `--list-saved` 读回该目录的历史。[DataCite 实测与复现](docs/reports/V0.1.4.md) · [Zenodo 保存示例](docs/reports/V0.1.3.md)

## 使用论文雷达

准备好模型 3（论文元数据）、4（含全文）或 5（含分析）后，在设置了该库 `RADAR_DB_*` 的终端启动。工作目录决定本地词表路径。在这个目录外启动时将 JAR 路径写为绝对路径。

~~~sh
java -Djava.net.useSystemProxies=true -jar target/research-radar-0.4.7-web.jar --radar.web.scan-enabled=true
~~~

打开「论文雷达」，点击「扫描 arXiv」。展开扫描记录可查看窗口、页数、实收、筛选和身份变化，再按标题、摘要或基础编号检索。学科筛选包含交叉收录；排序使用首次提交或最近修订时间。展开一篇论文即可阅读原始摘要并查看作者、已观察版本、出版信息和 arXiv 链接。[本机论文页](http://127.0.0.1:8080/papers)

也可以用 `java -Djava.net.useSystemProxies=true -jar target/research-radar-0.4.7-all.jar --scan-arxiv` 扫描同一数据库。CLI 返回本轮 JSON 证据。首次建空库后即可单独扫描论文；数据集工作台另需显式导入数据集历史。默认窗口为最近 168 小时 UTC 的首次提交时间。cs.SE（含交叉收录）直接入选，cs.AI、cs.CL、cs.LG、cs.HC 还须题名或摘要命中短语。要调整交叉类别主题，把内置词表复制到工作目录的 `config/paper-keywords.txt` 后编辑，每行一个短语。保留历史时可比较窗口内再次出现的版本；窗口外旧论文可能已修订。论文库记录预印本及作者提供的出版说明，同行评审状态需要独立证据。[默认论文词表](src/main/resources/researchradar/paper-keywords.txt)

每轮最多取 **12 页 × 25 条**。运行详情分别给出每页平台总数、已核对的访问位置、不同版本身份、入选次数、入选不同版本和首次入库的基础编号数。300 个位置可能含重复版本。总数变化、位置重叠或异常页会留下证据，此时剩余数显示未知。到达预算时只提交已完成的有效页；网络或结构错误时只提交失败事件。页数和 180 秒总时限独立生效。

“既有论文出现未见版本”包括首次观察到更高版本和补录较低版本。展开新版运行的“逐版本比较”可看到分类，同版本重复确认、同版字段更新也单列。平台给的 PDF 地址作为文本保留；仅对官方域名、基础编号和具体版本都匹配的链接显示“已核验版本 PDF”。缺少链接、缺少版本或核对不符时仍可阅读论文元数据。

| 本机论文 API | 用途 |
| --- | --- |
| GET `/api/v1/papers` | `q` 字面检索，`category` 精确类别，`sort=published或updated`，`page` 从 0 开始，`size` 为 1–100，默认 10 |
| POST `/api/v1/paper-scans` | 显式启用写入后，以空正文和 `X-Radar-Scan: 1` 提交。202 返回运行 ID，本实例已有论文任务时返回 409 |
| GET `/api/v1/paper-scans` | 当前进程活跃 ID、未获提交确认的提示、数据库中最近 20 轮证据。CLI 和 Web 的已提交记录均可读取 |

### 获取和核对一篇论文

在「版本详情与全文」选择具体的 v1、v2 等版本。先核对作者与摘要，点击「获取全文」。工作台在后台下载和解析，完成后显示文件字节数、SHA-256、解析器、页数及空白页数。用「物理页码」切换文字，点击「核对该版本官方 PDF」打开原站对照。刷新保留版本和页码。已缓存版本再次点击只核验本机文件。完整性异常时先核对备份和数据库记录。

| 访问方式 | 资源 |
| --- | --- |
| GET 或受保护的空 POST | `/api/v1/paper-versions/{key}/{version}` 分别读取详情或接纳任务 |
| GET | `/api/v1/paper-versions/{key}/{version}/pages/{page}` 返回从 1 开始的物理页及来源证据 |

`key` 是库内基础编号，旧式编号如 `cs/9901234` 在 URL 中写作 `cs~9901234`。PDF 缓存在启动目录的 `data/papers`，数据库记录同一文件的哈希及逐页文字。日常启动应固定数据库和工作目录。全文功能要求文件系统支持硬链接，当前私有目录权限使用 POSIX 模式。工作台只监听本机，PDF 下载链接指向 arXiv。逐篇许可证未核实时显示「未知」。

## 用浏览器或 curl 查阅已有数据库

先完成构建，在已设置项目数据库环境变量的终端启动服务。连接参数为 `RADAR_DB_NAME`、`RADAR_DB_USER`、可选的 `RADAR_DB_PASSWORD`、`RADAR_DB_PORT`（默认 5432）及 `RADAR_DB_SCHEMA`（默认 research_radar）。就绪条件为已显式初始化、已导入的关系模型 2 至 6，有效空历史也可就绪。初次准备见下节。密码只通过本机进程环境提供。

~~~sh
java -jar target/research-radar-0.4.7-web.jar
~~~

保持 Java 进程运行，在浏览器打开 [本机科研工作台](http://127.0.0.1:8080/)。Web JAR 自带生产页面。也可以从另一个终端查询，完成后按 Ctrl-C 结束服务。端口占用时可在命令末尾加 `--server.port=8081`。服务供本机使用，无用户认证。

~~~sh
curl -i http://127.0.0.1:8080/api/v1/health
curl -s 'http://127.0.0.1:8080/api/v1/candidates?page=0&size=20'
curl -s http://127.0.0.1:8080/api/v1/candidates/0
curl -s http://127.0.0.1:8080/api/v1/runs
~~~

| GET 路径（前缀 `/api/v1`） | 成功响应 |
| --- | --- |
| `/health` | `status=UP`、`database=READY`，已核对连接、格式、导入标记及表列读取权限 |
| `/candidates` | `page,size,total,items`。默认按组号递增，每项有 `id,doi,title,sourceCount,firstSeen,lastSeen,latestTitle,latestTitleEvidence,channels,landingPage` |
| `/candidates/{id}` | `id,identity,sources,conflicts`，来源中有平台身份、全部快照和观察时期 |
| `/config` | 当前有效词表与来源、时间窗口、两端请求预算、写开关和数据库模型要求 |
| `/scans` | `active`（空闲时为 null）和 `finished`（最近完成在前，至多 100 项），均来自本进程 |
| `/scans/{runId}` | 单个在册任务的完整状态 |
| `/runs` | 同一分页结构。默认按 Run ID 原文升序，`sort=startedAt-desc` 按实际启动时间倒序（空值最后，同刻按 Run ID 升序），每项有 `runId,published,startedAt,observedAt,windowStart,windowEnd,counts` |
| `/runs/{runId}` | `runId,published,event`，含提交时保存的窗口、词表、来源证据、计数与变化成员 |
| `/runs/{runId}/report` | 数据库中的 UTF-8 简报原文，媒体类型为 `text/plain`，可读取尚未发布的简报 |

候选列表和运行列表使用零基页号，默认每页 20 条，容量可取 1–100。越过末页返回 200 和空数组。两表都在 PostgreSQL 内排序分页。候选详情的 `id` 是该数据库内稳定的追加位置，DOI 原文可从摘要复制，规范化键可从详情读取。详情会读取并校验完整历史，成本随库增长。运行的 `published` 表示数据库上次登记的简报发布确认。

### 在工作台完成一次查阅

1. 在「资源检索」输入题名片段或 DOI。选字结束后停顿 300 毫秒即查询。在等待期间点渠道、排序、容量或翻页，会一起提交新词，从新结果的第一页开始。已生效条件下翻页会保留原词。每页可选 10、20、50 条。
2. 点题名进入详情，点「返回资源检索」恢复条件与页号。「标题依据」可以展开核对来源、时期和快照。详情默认跟随最近一期，选择编号即可固定正在阅读的时期。
3. 在「运行历史」进入某次运行，查看阅读版科研简报。用「原文模式」核对库内 Markdown，也可以直接复制或下载。在 CLI 运行结束后，点总览、候选或运行列表上的「刷新数据」重新读取。
4. 浏览器等待接纳响应超时后，先看「扫描任务」和「运行历史」。任务显示进程内执行状态，运行事件证明数据库提交，发布标记记录上次简报文件核验结果。

### 查看配置、任务和科研简报

~~~sh
base=http://127.0.0.1:8080/api/v1
curl -s "$base/config"
curl -s "$base/scans"
curl -s "$base/runs?size=5"
# 输入上一步返回的一个 runId
read -r run_id
curl -i "$base/runs/$run_id/report"
# 已显式启用写入时，将同一份原文恢复到启动目录的 data/reports/
curl -i -X POST -H 'X-Radar-Scan: 1' "$base/runs/$run_id/recover-report"
~~~

配置接口每次读取启动目录的 `config/keywords.txt`。缺少覆盖文件时，`keywordSource` 为 `BUILTIN`，使用覆盖文件时为 `LOCAL`。空词表、损坏编码或读取失败返回 503 和 `KEYWORDS_UNAVAILABLE`。运行中的扫描继续使用接纳后实际加载的那份词表。配置和任务列表可在数据库离线时读取。

运行摘要的 `startedAt` 记录实际启动，`observedAt` 记录状态行锁内观察时间，窗口两端均含边界。`counts` 保留该轮新增、重复、变化、未命中跟踪确认、未命中跟踪变化与入库后总数。简报 GET 可在本地文件丢失时使用。前端可以用文本节点展示响应，平台标题或描述里的 HTML 标签也按文本处理。

恢复 POST 固定写入 `data/reports/{runId}.md`。成功返回 200 和 `{"runId":"…","published":true}`；字节一致时重复请求也成功。事件不存在返回 404，名称冲突返回 409 和 `REPORT_CONFLICT`，文件写入或核验失败返回 500 和 `REPORT_FILE_FAILED`。503 和 `PUBLICATION_UNCONFIRMED` 表示文件已核验，数据库发布登记仍待确认，可用相同 ID 重试。

### 搜索候选

~~~sh
curl -sG 'http://127.0.0.1:8080/api/v1/candidates' \
  --data-urlencode 'q=软件工程' --data 'channel=DATACITE' \
  --data 'sort=lastSeen-desc' --data 'size=5'
~~~

| 参数 | 省略时 | 取值与含义 |
| --- | --- | --- |
| `q` | 所有文本 | 最多 200 个 Unicode 码点，按 URL 解码后的原文计数。空串或全为 Java 空白字符时关闭文本筛选。有正文时保留两端空白。拒绝 NUL |
| `channel` | 所有渠道 | 精确取 `ZENODO` 或 `DATACITE`。与 q 合用时，该渠道的一条来源证据必须满足 q |
| `sort` | `id-asc` | 另支持 `firstSeen-desc`、`lastSeen-desc`。先比组的 UTC 秒，再比纳秒，时间完全相同按组号升序 |
| `page`、`size` | 0、20 | 十进制数字，页号 0–2147483647，容量 1–100 |

每个已知键只接受一个值。搜索范围是每个来源最后一个观察时期实际引用的全部快照。每个标题、每段描述以及记录自身 DOI 分别参与字面子串匹配。数据库按默认排序规则转小写，再按 C 规则查找子串。用 `--data-urlencode` 传入百分号、加号或引号可保留原文。多个来源或文本命中同一组时，`total` 只计一次。

`title`、`doi` 仍取首来源首快照。新增的 `latestTitle` 是全组最近一次观察的代表快照首标题，同一时刻依次取较小来源号、该来源最后一期、较小快照号。即使在其他来源或描述中命中，摘要也展示同一份组级证据。可按 `latestTitleEvidence` 的 channel、recordId、sourceIndex、periodIndex、snapshotIndex 在详情中复核。这些字段描述本库观察到的内容；平台此后可能已更新。

错误响应含 `code` 与中文 `message`。已知查询参数重复、值非法或候选编号非法返回 400，缺失资源返回 404，连接失败、未导入、版本不兼容或存档不可读返回 503，其他内部错误返回 500。[候选查询契约与响应样本](docs/reports/V0.3.1.md) · [五个 GET 接口的基础契约](docs/reports/V0.3.0.md)

## 通过本机 Web 触发一次数据库扫描

先按下节准备好已导入历史的模型 2 至 5 数据库。在准备保存日志和简报的工作目录中启动 Web JAR。下面的示例从项目根目录运行。默认启动只开放查询，显式追加启动参数才能提交任务。

~~~sh
java -jar target/research-radar-0.4.7-web.jar --radar.web.scan-enabled=true
~~~

在另一个终端执行一次 POST。这会使用本机词表、原有 168 小时窗口及双源请求预算进行正式扫描，成功时写入 PostgreSQL。请求须使用空正文、无查询串和固定控制头。

~~~sh
curl -i -X POST -H 'X-Radar-Scan: 1' http://127.0.0.1:8080/api/v1/scans
~~~

看到 **202 Accepted** 后，将响应中的 `statusPath` 接到 `http://127.0.0.1:8080` 后，用 GET 查看进度。也可按下面的提示输入返回的标识。重复 POST 会申请新一轮任务。

~~~sh
read -r run_id
curl -s "http://127.0.0.1:8080/api/v1/scans/$run_id"
curl -s "http://127.0.0.1:8080/api/v1/runs/$run_id"
~~~

| 任务的 state | 如何解读 |
| --- | --- |
| ACCEPTED / RUNNING | 已登记或正在执行。stage 表示当前步骤，来源批次完成后可读取其计数 |
| SUCCEEDED | 历史和事件已提交，简报与日志均已发布 |
| FAILED | 前置条件、配置、采集或存储失败。stage 标出首先失败的步骤 |
| PARTIAL | 历史已提交。查看 stage、reportStatus、logStatus 定位连接清理或文件发布问题 |
| COMMIT_UNKNOWN | 客户端未取得提交确认。使用相同 ID 查 `/runs/{runId}` 核对库内证据 |

同一实例已有任务时返回 409。禁止写入或来源不受信时返回 403，传入正文或查询串返回 400。数据库未就绪会得到已接纳任务的 `FAILED / PRECONDITION`，接下来可以先按下节准备数据库。查询已登记的失败任务仍返回 200。进程仅保留一个活跃任务与最近 100 个终态，重启或淘汰后任务查询返回 404；已提交事件保留在数据库中。要恢复已提交的原始简报，可在同一工作目录执行 CLI 的 `--db-recover-report "$run_id"`。

所有 API 均要求服务绑定 `127.0.0.1`，连接两端均为该地址，Host 为该地址及实际端口，Origin 缺省或与本机 HTTP 地址完全相符。服务使用浏览器的自定义头预检规则，未开放跨源访问。固定控制头用于防止网页跨源触发，可以运行本机程序的用户仍能发出合法请求。仅在可信本机直接使用，避免反向代理或端口转发。每个独立 Web 进程与 CLI 都能自行采集，写库由原有 PostgreSQL 状态行锁串行化。

## 在本机迁移一份历史

V0.2.0 增加四个独立的 JDBC 命令。迁移的输入是一次完整的 v2 文件快照，范围包含其中已导入的六字段旧记录。准备好一份数据库后，可以在没有采集网络访问的情况下反复验证。

**准备数据库。** 已有本机 PostgreSQL 时，在项目专用库上给登录角色建 schema 的权限即可。下面是 macOS 上从零创建独立环境的例子。Homebrew 提供与本轮验收相同的大版本。选择空闲端口，保留终端中的 `rr_pgdata` 路径以便启停。管理员和应用角色的密码在交互提示中输入。[PostgreSQL 的 macOS 安装选项](https://www.postgresql.org/download/macosx/)

~~~sh
brew install postgresql@18
export PATH="$(brew --prefix postgresql@18)/bin:$PATH"
umask 077
mkdir -p private
rr_pgdata=$(mktemp -d "$PWD/private/pg-XXXXXX")
initdb -D "$rr_pgdata" -E UTF8 --locale=C -A scram-sha-256 -U radar_admin -W
export PGHOST=127.0.0.1 PGPORT=55432 PGUSER=radar_admin
pg_ctl -D "$rr_pgdata" -l "$rr_pgdata/server.log" -o "-h 127.0.0.1 -p $PGPORT" -w start
createuser -P radar_app
createdb -O radar_app radar_v020
createdb -O radar_app radar_v020_it
~~~

**配置连接。** 在 zsh 中读取应用角色的密码。应用用 `jdbc:postgresql://127.0.0.1:端口/库名` 建立连接，端口默认 5432。`RADAR_DB_SCHEMA` 默认 `research_radar`，也可选 `research_radar_` 加小写字母、数字或下划线的新名称，标识符总长最多 63 字节。独立的 schema 可保存另一份历史。

~~~sh
export RADAR_DB_NAME=radar_v020 RADAR_DB_USER=radar_app RADAR_DB_PORT=$PGPORT
read -rs 'RADAR_DB_PASSWORD?请输入 radar_app 的密码：'
echo
export RADAR_DB_PASSWORD
export RADAR_TEST_DB_NAME=radar_v020_it
~~~

**执行迁移。** 在项目根目录运行下列命令可用公开的合成样本复验。使用自己的历史时，将复制来源换成待验收的 `history-v2.json`，并为不同历史选用新 schema。每次从副本所在的工作目录启动 JAR。重复导入相同历史返回成功，内容不一致返回 1 并报告冲突。

~~~sh
./mvnw clean package
jar="$PWD/target/research-radar-0.4.7-all.jar"
export RADAR_DB_SCHEMA=research_radar_example
rr_copy=$(mktemp -d)
mkdir "$rr_copy/data"
cp src/test/resources/researchradar/db/history-v2.json "$rr_copy/data/"
(cd "$rr_copy" && java -jar "$jar" --db-check && java -jar "$jar" --db-init)
(cd "$rr_copy" && java -jar "$jar" --db-import-history && java -jar "$jar" --db-import-history)
(cd "$rr_copy" && java -jar "$jar" --db-list > db.txt && java -jar "$jar" --list-candidates > json.txt && cmp db.txt json.txt)
./mvnw -Ppostgres verify
~~~

默认构建执行常规回归。显式 profile 另在 `RADAR_TEST_DB_NAME` 中创建、使用并清理每项测试的随机 schema。测试库名须与迁移库不同，两库使用同一应用角色和端口。若要停止上述示例集群，执行 `pg_ctl -D "$rr_pgdata" -m fast -w stop`。再次启动时重复上面的 `pg_ctl ... start` 命令。[模型与教学](docs/learning-notes.md) · [V0.2.0 迁移实测及建表 SQL](docs/reports/V0.2.0.md)

## 选择 PostgreSQL 承接下一轮扫描

在上一步已核对导入结果的同一个库和 schema 上，从简报应保存的目录执行。每次只选一个扫描命令。用数据库命令继续观察数据库历史，原 JSON 保留导入时的内容，后续两份历史独立演进。

~~~sh
(cd "$rr_copy" && java -jar "$jar" --scan-sources-db)
(cd "$rr_copy" && java -jar "$jar" --db-list)
~~~

首次启用需要先执行 `--db-init` 和 `--db-import-history`。若确实要从零开始，在**新建的工作目录**内创建 `data/history-v2.json`，内容为 `{"schemaVersion":2,"candidates":[],"claims":[],"legacy":[]}`，再向新 schema 显式导入它。只完成建表的库会拒绝提交扫描。原 JSON 继续供 `--list-candidates` 读取；采集未完成时，诊断保存在本地运行日志。

两个来源达到提交条件后，数据库才开始事务。锁最长等待 3 秒，每条 SQL 最长执行 30 秒，驱动连接预算为 5 秒，套接字单次读取等待上限为 45 秒。遇到「提交结果不确定」时，用原 Run ID 查询同一 schema 的运行事件。日志中的 `command` 标明本轮后端。简报或日志发布失败时进程返回 1，已确认提交的数据库历史仍然有效。

## 升级已有库并按 Run ID 恢复简报

先在已有应用连接环境中检查目标库、schema、格式与导入状态。以下命令使用与 JDBC 相同的连接参数。若报告表不存在，请核对目标或按前一节初始化新 schema。

~~~sh
export PGHOST=127.0.0.1 PGPORT="${RADAR_DB_PORT:-5432}" PGDATABASE="$RADAR_DB_NAME" PGUSER="$RADAR_DB_USER"
rr_schema="${RADAR_DB_SCHEMA:-research_radar}"
psql -X -v ON_ERROR_STOP=1 -v schema="$rr_schema" <<'SQL'
SELECT current_database(), :'schema' AS schema, format_version, imported
FROM :"schema".migration_state;
SQL
~~~

升级前先备份。下例将一个完整 schema（包括运行事件及简报原文）导出到新的私有目录。psql 和 pg_dump 可使用本机 .pgpass 或交互输入密码。将备份另存至持久位置，可在独立空库中恢复并核对。JSON 模式请先等待扫描结束，在没有写入者时复制工作目录里的 data 目录，保留历史、简报和运行日志。

~~~sh
umask 077
mkdir -p "$HOME/Research Radar Backups"
rr_backup=$(mktemp -d "$HOME/Research Radar Backups/history-XXXXXX")
pg_dump --schema="$rr_schema" --format=custom --file="$rr_backup/history.dump" &&
  pg_restore --list "$rr_backup/history.dump" > "$rr_backup/contents.txt"
~~~

V0.4.9.1 的 `--db-init` 创建模型 11。已有模型 1 至 10 通过显式 `--db-upgrade` 在单事务内补齐缺少的模块并回读历史。先停写、备份，在独立库恢复并核对，正式库需作者确认后才执行升级。正式启用与回退步骤见 [V0.4.9.1 报告](docs/reports/V0.4.9.1.md)。

### 模型 1 正式启用操作单（等待确认）

以下命令针对本机模型 1。先停止会写入该 schema 的 CLI、Web 或批处理，进入项目根目录，在同一终端加载既有正式连接环境。核对当前库名及 schema；复审用的测试库不作为正式目标。第一段只读取数据库，将备份和对照文件写入新建的私有目录。V0.4.2 曾完成隔离恢复演练。[此前演练记录](docs/reports/V0.4.2.md)

~~~sh
set -eu
rr_root="$PWD"
rr_cli="$rr_root/target/research-radar-0.4.7-all.jar"
rr_web="$rr_root/target/research-radar-0.4.7-web.jar"
export RADAR_DB_SCHEMA="${RADAR_DB_SCHEMA:-research_radar}"
export PGHOST=127.0.0.1 PGPORT="${RADAR_DB_PORT:-5432}"
export PGDATABASE="${RADAR_DB_NAME:?请先加载正式连接环境}" PGUSER="${RADAR_DB_USER:?}"
if [ -n "${RADAR_DB_PASSWORD:-}" ]; then export PGPASSWORD="$RADAR_DB_PASSWORD"; fi
test -r "$rr_cli" && test -r "$rr_web"
test "$PGDATABASE" != "${RADAR_TEST_DB_NAME:-}"
rr_state() {
  psql -XAt -v ON_ERROR_STOP=1 -v s="$RADAR_DB_SCHEMA" <<'SQL'
SELECT current_database(), :'s', format_version, imported,
       (SELECT count(*) FROM :"s".candidate_group)
FROM :"s".migration_state WHERE singleton;
SQL
}
rr_state
umask 077
mkdir -p "$HOME/Research Radar Backups"
rr_backup=$(mktemp -d "$HOME/Research Radar Backups/model1-XXXXXX")
pg_dump -Fc -n "$RADAR_DB_SCHEMA" -f "$rr_backup/schema.dump"
pg_restore --list "$rr_backup/schema.dump" > "$rr_backup/contents.txt"
cp -p data/datasets.properties "$rr_backup/datasets.properties"
~~~

升级前后用同一函数逐表比较原模型的八张历史表。每行内容含显式位置，排序后计算表摘要，便于发现记录、内容或位置变化。状态行已经由 `rr_state` 单独读取，版本号应从 1 变为 7。

~~~sh
rr_history_digest() {
  psql -XqAt -v ON_ERROR_STOP=1 -v s="$RADAR_DB_SCHEMA" <<'SQL'
BEGIN ISOLATION LEVEL REPEATABLE READ READ ONLY;
SELECT format($q$SELECT %L,count(*),md5(coalesce(string_agg(h,'' ORDER BY h COLLATE "C"),''))
 FROM (SELECT md5(row_to_json(t)::text) h FROM %I.%I t) rows$q$, n, :'s', n)
FROM unnest(ARRAY['candidate_group','source_evidence','metadata_snapshot','observation_period',
                  'period_snapshot','source_claim','claim_identity','legacy_record']) n ORDER BY n
\gexec
COMMIT;
SQL
}
rr_history_digest > "$rr_backup/before.txt"
cat "$rr_backup/before.txt"
~~~

**在这里等待用户确认正式库名、schema 和备份位置。** 确认后才执行下一段。模型 1 已完成导入时直接升级，使用已有 imported 标记。若任一步检查失败，停止启动服务并保留现场；回退可用 `pg_restore --single-transaction --exit-on-error -d "$rr_empty_db" "$rr_backup/schema.dump"` 在另行准备的独立空库恢复，核对后再确认切换。

~~~sh
java -jar "$rr_cli" --db-upgrade
rr_state
rr_history_digest > "$rr_backup/after.txt"
cmp "$rr_backup/before.txt" "$rr_backup/after.txt"
cmp data/datasets.properties "$rr_backup/datasets.properties"
java -jar "$rr_cli" --db-list > "$rr_backup/candidates-after.txt"
java -jar "$rr_cli" --db-list-runs
mkdir -p data
install -d -m 700 data/papers
java -Djava.net.useSystemProxies=true -jar "$rr_web"
~~~

先在只读工作台核对候选与运行，打开 [本机论文页](http://127.0.0.1:8080/papers)；新建的论文表应为空。准备正式采集时从同一运行目录和连接环境重新启动 Web JAR，并追加 `--radar.web.scan-enabled=true`。

从**原扫描的工作目录**执行以下命令。将 `run_id` 设为扫描启动时打印或列表显示的完整标识。

~~~sh
java -jar "$jar" --db-list-runs
read -r run_id
java -jar "$jar" --db-run "$run_id"
java -jar "$jar" --db-recover-report "$run_id"
~~~

`--db-run` 展示原始窗口、词表、来源分页证据、观察时刻、六项计数和实际变化成员。查到事件即可确认历史已提交；查不到或数据库不可达时，提交结果仍待核对。简报恢复需要本机数据库可连接，可以关闭两个采集端点。文件发布到当前目录的 `data/reports/<run-id>.md`。若文件已存在，工具逐字节核对，一致时确认发布，冲突时保留现场并以 1 退出。若要同时保留人工修改稿与原稿，可在另一工作目录恢复原稿。

数据库记录最近成功核验过文件这一事实。移动、删除或修改本地文件后，重新执行恢复命令可核验当前位置。发布使用支持同目录硬链接的文件系统。本地运行日志记录当时的执行结果，恢复后的发布状态可从数据库读取。旧版扫描发生时尚未保存事件，查询和恢复适用于升级后提交的数据库扫描。[故障注入与实测](docs/reports/V0.2.2.md)

## 按需运行原有批处理与阅读结果

构建一次后，手动执行 `./scripts/run-daily.sh`。脚本根据自身位置进入项目目录，运行固定版本的 all JAR。macOS 可自动定位 JDK 21，也可用 `JAVA_HOME` 指定 JDK 的绝对路径。Linux 需要设置 `JAVA_HOME`。更新代码后，请先重新构建。

要让每日扫描的结果出现在工作台，在启动 Web 的同一套已导出 `RADAR_DB_*` 环境下执行 `./scripts/run-daily.sh --db`。两者从同一工作目录运行可共用词表与简报目录。如果 Web 在其他工作目录启动，请将 `RADAR_WORK_DIR` 设为那个目录的绝对路径。数据库模式调用一次 `--scan-sources-db`，连接、提交或发布异常由该命令的退出码报告。无参数或显式 `--json` 均选择 JSON 后端。以上两种后端每轮只选一种。

想从项目以外的目录验证一轮，可以在项目根目录执行以下命令。生成的文件都留在打印出的隔离目录；再用同一个目录运行才能比较历史。线上结果可能随索引变化。

~~~sh
daily_script="$PWD/scripts/run-daily.sh"
daily_work=$(mktemp -d)
echo "$daily_work"
(cd / && RADAR_WORK_DIR="$daily_work" "$daily_script")
echo "退出码 $?"
~~~

| 工作目录内的位置 | 阅读目的 |
| --- | --- |
| `data/reports/<运行标识>.md` | 本轮新增、命中原因、已有身份的变化与覆盖范围。零新增也有简报 |
| `data/runs/<运行标识>.json` | 实际起止、查询窗口、词表、各端请求诊断、提交计数和简报状态 |
| `logs/daily/<批次>/stdout.log` 与 `stderr.log` | 脚本分别保存程序的完整输出与错误；标准输出中的运行标识可定位上面两份文件 |
| `data/history-v2.json` | 跨轮累积的证据；用 `--list-candidates` 查看完整快照与时期 |

**设置每天的启动时间。** 两份配置均以调度器本地时间 08:00 为例。macOS 的 plist 用一个字符串保存整个脚本绝对路径，路径内可以有空格。复制示例到自己的工作位置，替换路径后可用 `plutil -lint 文件路径` 验证。Linux 的用户级 cron 行按「分、时、日、月、星期」指定时刻，需替换 JDK 和脚本路径，保留引号。示例供人工配置，本轮只验证脚本与配置文件。[launchd 示例](scripts/examples/org.researchradar.daily.plist) · [cron 示例](scripts/examples/daily.cron)

**读退出结果。** 退出 0 表示双源完成、所选后端已提交，简报和运行日志均已发布。预算截断也可能退出 0，应查看各端覆盖说明。退出非零时先读 stderr，再看同一运行标识的 JSON。历史已提交而报告失败时，重跑会对照已经更新的历史。日志目录本身不可写时，以 stderr 为准。程序正常返回后脚本释放 `logs/daily/active` 目录锁。强杀或断电可能遗留这个空目录，人工确认该工作目录已无运行中的脚本及 Java 扫描后，可用 `rmdir` 清理。不要移除历史旁的固定文件锁。

## 调整本次扫描的关键词

可执行 JAR 已内置默认词表。要按自己的研究主题检索，在**启动 Java 的目录**创建 UTF-8 文件 `config/keywords.txt`。例如，以下词表启用三个短语。

~~~text
# 代码智能体与代码评审
coding agent
code review
developer-LLM interaction
~~~

每行是一个完整短语，直接写原文，无需在两侧加引号。程序去掉首尾空白，忽略空行及以 `#` 开头的整行注释，保留词内的空格和符号。大小写不同的重复词只启用一次，采用第一次出现的拼写和顺序。自定义文件**整份替换**内置词表，保存修改后从同一目录再次扫描即可生效。空词表、无效 UTF-8、目录或无法读取的文件会在第一次网络请求前报错。

从源码运行时，可先执行 `mkdir -p config`，再用 `cp -n src/main/resources/researchradar/keywords.txt config/keywords.txt` 复制一份起始词表。个人词表已加入 Git 忽略规则。每次扫描都会打印实际采用的来源和完整词表。[默认词表](src/main/resources/researchradar/keywords.txt)

## 命令

以下参数接在 `java -jar target/research-radar-0.4.7-all.jar` 后面。

| 参数 | 作用 |
| --- | --- |
| 无参数 | 按顺序展示三条本地模拟记录 |
| `'  持续集成  '` | 在模拟记录的标题、描述中查找关键词，示例命中 DEMO-002 |
| `--save-demo` | 将三个模拟对象并入本地历史 |
| `--list-saved` | 从磁盘读取历史，按首次加入顺序展示 |
| `--fetch-zenodo` | 固定用 `"software engineering"` 请求一页五条，打印 HTTP 状态与原始正文 |
| `--scan-zenodo` | 读取本次词表，在同一窗口串行翻页，统一筛选、保存并报告每条新发现的命中词 |
| `--scan-datacite` | 在 DOI 索引中请求 Dataset 首页，显示每条有效候选、原始出版值、仓储账户、页面链接及本地命中词 |
| `--preview-sources` | 使用同一词表与 UTC 窗口，分别读取两张首页、按相同规则匹配、报告 DOI 配对 |
| `--scan-sources-preview` | 同一窗口内分别翻页，展示成功批次的身份组、逐条命中、版本关系与身份冲突 |
| `--scan-sources` | 两端正常结束后提交 JSON 历史并发布简报，每日脚本默认使用此命令 |
| `--scan-sources-db` | 两端正常结束后向已迁移的 PostgreSQL 增量提交并发布简报 |
| `--list-candidates` | 离线读取 JSON，展示身份、快照、观察时间、冲突及旧记录关联 |
| `--import-legacy` | 从同一启动目录的六字段历史显式导入，重复运行可安全核对 |
| `--db-check` | 连接指定库，显示 PostgreSQL 与 JDBC 驱动版本 |
| `--db-init` | 显式建好项目 schema 和表 |
| `--db-import-history` | 锁内导入并回读核对启动目录的 data/history-v2.json，输出身份审计 |
| `--db-list` | 从数据库重建历史，使用原列表格式展示 |
| `--db-upgrade` | 在一个事务中将既有关系模型 1 升级到 2 |
| `--db-list-runs` | 列出已提交的扫描标识与发布确认状态 |
| `--db-run <run-id>` | 查指定运行在提交时的状态、计数与变化明细 |
| `--db-recover-report <run-id>` | 从数据库原文发布或核验同名 Markdown |

核对和恢复命令各需一个 Run ID。单个空白关键词会打印用法。无匹配的本地关键词会显示匹配数 0。原文命令和四种本地用法的行为由原有回归测试覆盖。

## 怎样读多页身份组报告

先核对每端的「实收 = 有效 + 跳过」、请求页数及结束原因。两个来源每页均取 25 条，Zenodo 最多 10 页，DataCite 最多 20 页。自然停页说明本轮没有继续请求的信号。总数漂移、原始 ID 缺失，或不同 ID 数已达精确总数仍有 next 时，覆盖比例无法核实。某来源后页失败会保留该端已核验页的诊断，进程退出 1，组数只计成功来源。

若看到「逻辑请求页数 5，应用层尝试 6，重试 1」，说明有一页发了第二次 GET。只有完整成功响应参与本页计数。每页可多试一次，每来源共用三个额外 GET 和 180 秒。若服务要求的等待超过预算，报告会给出原因。线上结果、固定故障用例和各项预算见本轮报告。[V0.1.6.1 稳定性报告](docs/reports/V0.1.6.1.md)

要复核同一 168 小时窗口，在 `-jar` 前加 `-Dresearchradar.preview.windowEnd=2026-12-02T19:18:34.455Z`。这个选项对两个多源分页命令生效，默认仍取启动时刻。即使窗口相同，在线索引也可能更新。

再看每组保留的发现。两个渠道的同一自身 DOI 各出现一次，就有两条记录和一个 DOI 组。若仅一条匹配两个词，报告计一条命中记录、两次逐词命中和一个推荐组。缺 DOI 时使用渠道与原始 ID。同一概念下的两个版本 DOI 可各自成组，版本标签及关系方向保留在声明它们的记录下。只读预览到此结束。保存命令接着比较历史，返回成功提交的明细。[设计、固定样例和线上证据](docs/reports/V0.1.6.md)

## 怎样读双源首页预览

先看每个来源的查询状态和下一页信号，再看“首页实收 = 有效 + 跳过”。关键词命中数和缺 DOI 数均以该来源的有效记录为分母。一个来源失败时，错误流说明平台及原因，另一个来源仍可提供本页结果，进程退出码为 1。两个来源都成功时，末尾按记录自身 DOI 逐对显示来源、平台 ID 和原始拼写。

例如，同一数据集可在 Zenodo 和 DataCite 各出现一次，两边的创建时间分别代表仓储记录创建和 DOI 记录进入索引。相同概念下的两个版本可各有 DOI，题名也可能完全相同。V0.1.5 真实首页预览各取得 25 条有效候选，Zenodo 命中 15 条，DataCite 命中 20 条，两页有 5 对记录 DOI 相同。这些数字的观察范围仅限这两页。[实测窗口、配对与复现](docs/reports/V0.1.5.md)

## 怎样读 DataCite 预览

`created` 表示 DOI 记录进入 DataCite 系统的时刻。仓储可以先创建草稿、以后才公开，因此首次公开时间需要另外的证据。程序把同一个 168 小时闭区间用于查询、逐条核验和报告，显式设置 `sort=-created`。每次只请求第一页，即使报告列出了下一页链接。[DataCite 日期语义](https://support.datacite.org/docs/what-is-the-difference-between-the-created-and-registered-date-in-the-datacite-rest-api) · [分页说明](https://support.datacite.org/docs/pagination)

报告先列平台候选总数 `meta.total`、首页实收、有效和跳过条数。随后逐条展示有效 DOI，包括本地未命中的候选。平台还能从主题、出版者等字段选出候选，本地只在每个标题或每段描述内查找连续子串。末尾给出命中记录数和四项缺失计数。缺描述的记录仍可凭标题命中。[查询涉及的字段](https://support.datacite.org/docs/queries)

出版值旁标明字段出处。程序优先显示提交者的 `Issued` 日期，其次采用 `published`，最后采用 `publicationYear`。例如 `2020-03` 就按年月显示。仓储由 `relationships.client.data.id` 标识，`cern.zenodo` 算作可能来自 Zenodo。账户缺失时才检查页面主机是否恰为 `zenodo.org` 或 `www.zenodo.org`。

一次打包 JAR 实测得到 **292 个平台候选、25 条首页有效记录、8 条本地命中**。25 条的仓储账户均为 `cern.zenodo`，其中包含同一资源的概念 DOI 和版本 DOI。这里的计数单位是本页 DOI 记录，V0.1.6 可用多页命令单独查看跨来源身份组。[窗口、输出节选与两个来源的实物对照](docs/reports/V0.1.4.md)

## Zenodo 扫描选取哪些记录

- **平台候选。** 例如 `("coding agent" OR "code review") AND created:[起点 TO 终点]` 将两个短语都限制在同一个 168 小时 UTC 闭区间。每页发送相同的 `q` 和 `type=dataset&size=25&sort=mostrecent`，只有页号递增。Zenodo 的搜索端点允许匿名每页最多 25 条、每分钟最多 30 次请求。[搜索指南](https://help.zenodo.org/guides/search/) · [Records API](https://developers.zenodo.org/#records) · [搜索限流公告](https://newsletters.zenodo.org/archive/api-announcement-2026-nov)
- **字段转换。** 每条数据集需要 ID、标题、来源、发布日期和页面链接，解析器把来源设为 Zenodo。`created` 用来核对窗口，`metadata.publication_date` 写入发布日期。描述可省略，JSON `null`、空串和纯空白也表示缺失。有正文时完整保留原文，包括首尾空白、HTML 和换行。描述类型错误会跳过该条，报告列出页号、序号和原因。[映射规则和字段表](docs/architecture.md)
- **本地筛选。** `DatasetFilter` 在标题和描述原文中忽略大小写查找连续子字符串。任意一词命中，当前输入就入选一次，同时保留它命中的全部词。平台还可以命中其他索引字段，HTML 标签也可能打断短语。主题相关性需要研究者判断。
- **历史与报告。** 在同一次保存中按“来源原文 + ID 原文”判重，保留首次写入的内容和顺序。报告中有三组可核对的数量关系。原始数等于有效数加跳过数，有效数等于筛选命中数加筛选排除数，命中数等于新增数加重复数。保存后的历史总数还包括以前已存的记录和模拟记录。

## 怎样读 Zenodo 分页结果

V0.1.3 的一次真实扫描取得 121 个不同候选 ID，分五页自然结束，121 条均通过字段校验。**3 条缺少描述，其中 2 条标题命中并新增，1 条标题未命中。** 全批命中 54 条，相对于 21 条旧历史的副本，新增 33 条、重复 21 条。若要看字段规则本身的影响，可以复跑同一份五条固定响应，两个版本只在 `105` 的去留上有差别。[固定响应对照、真实窗口与磁盘核对](docs/reports/V0.1.3.md)

| 观察到的分页信息 | 程序如何处理 |
| --- | --- |
| 非空页有合法的下一页号，或计数显示尚有记录 | 从已配置的端点构造下一页，继续使用原查询条件 |
| 没有下一页链接且页已满 | 可用精确计数已取足时结束，计数未知时在预算内再探测一页 |
| 短页或空页，且没有后续信号 | 到达自然终点。第一页就是空页时，获取数为 0 |
| 第十页仍需继续 | 保存已获取的批次，注明“有限覆盖”及剩余候选是否可确认 |
| 任一页失败、整页重放、页号异常或空页仍指示有后续 | 以状态 1 退出，标准错误注明页号和原因，历史保留原字节 |

覆盖比例的分子统计所有可辨认的不同候选 ID，包括未通过字段校验或本地筛选的候选。跨页重复仍计入实际获取条数。各页总数变化、只有下界或候选缺 ID 时，报告给出无法核实的原因。各次请求看到的搜索索引可能变化。

## 历史文件放在哪里

多源 JSON 命令使用 `data/history-v2.json`。组内有一条命中，就保存该组各平台取得的不同元数据快照。后续只改变词表或重复返回同一快照时，最近发现时间可前移，快照数和首次发现时间保持稳定。每次提交满足「本轮推荐组 = 首次发现 + 历史重复 + 证据变化」。同一组可同时补充一个平台的证据并观察到另一个平台的元数据变化，统计中只占一个变化组。

缺 DOI 的记录按渠道及原始 ID 建组。某平台 ID 先缺 DOI、以后声明 DOI，或声明多个 DOI 时，各身份分别保留，列表会显示冲突。概念 DOI 与版本关系可在组内查看。出现有限覆盖提示时，本次只比较实际取得的组。既有身份本轮未命中也可更新，确认数和变化数单列；缺席的身份保留上次观察时间。任一来源失败时，终端仍可查看成功批次，退出码为 1。

在有旧历史的目录执行 `--import-legacy` 可保留六个原始字段。列表把导入记录单列，来源名及 ID 完全匹配且只有一个已观察身份时显示关联。旧档里的发现时间为未知。导入遇到同一来源及 ID 的不同旧内容会报告冲突，原文件可继续使用。

旧命令的默认历史是**启动 JVM 时所在目录**下的 `data/datasets.properties`。与旧版本共用 UTF-8 六字段 Properties，原有来源与 ID 可直接参与去重。首次列出空历史只读。首次成功保存（包括空批次）会创建文件。要保留自己的扫描历史，每次从同一工作目录启动。

缺描述的记录会显式写出类似 `dataset.0.description=` 的一行。重新打开历史时，详情显示“描述：未提供”。单独删掉整个属性会使历史缺键，程序报告文件损坏并保留原文件。含空描述的历史可使用 V0.1.3 及以上版本读取。DataCite 预览可以在没有 `data/` 目录的工作目录独立运行。

想单独体验首次和重复保存，可以在项目根目录执行这组命令。先确认启动器显示 Java 21。如果系统按目录切换版本，可以把 `java_bin` 设为 JDK 21 中 `bin/java` 的绝对路径。

~~~sh
java_bin=$(command -v java)
"$java_bin" -version
jar_path="$PWD/target/research-radar-0.4.7-all.jar"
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

`target/research-radar-0.4.7.jar` 是普通 JAR，含项目类与默认词表。`target/research-radar-0.4.7-all.jar` 还包含入口清单、Jackson 和 PostgreSQL JDBC 驱动，可复制到其他目录独立运行。另一个可执行的 `-web.jar` 携带 Spring MVC 与 Tomcat。JUnit 仅用于测试。[构建坐标、版本与插件](pom.xml)

开发工作台时，`frontend/src/pages` 对应导航里的页面，`frontend/src/api` 对应 HTTP 数据契约。修改 TSX 后重新打包并重启 Web JAR，即可使用真实同源 API 联调。需要快速调整样式时，在前端目录执行 `npm run dev`。Vite 端口只提供开发资源，业务请求需要打包后的同源服务。

~~~sh
cd frontend
npm ci
npm run check
npm run lint
npm test
npm run build
cd ..
./mvnw clean package
~~~

浏览器验收还需要已安装的桌面 Chrome、可用的独立 PostgreSQL 测试库和上文的数据库环境变量。下面的命令由 JUnit 启动最终制品、分配临时 schema 和回环来源，并调用 Playwright。可用 `RADAR_BROWSER_HEADFUL=1` 查看窗口，另加 `RADAR_CAPTURE=1` 更新报告截图。日常重跑默认不改截图。

~~~sh
./mvnw -Ppostgres -Dradar.browser=true verify
~~~

[测试结果与已知限制](docs/reports/V0.4.2.1.md) · [从一次检索学习前端工程](docs/learning-notes.md)

## 代码与教学材料

- 沿命令跟踪一次真实扫描。[入口](src/main/java/researchradar/Main.java) · [扫描命令](src/main/java/researchradar/ZenodoScanCommand.java) · [有界分页](src/main/java/researchradar/ZenodoScanBatch.java) · [HTTP 客户端](src/main/java/researchradar/ZenodoClient.java) · [JSON 解析器](src/main/java/researchradar/ZenodoDatasetParser.java)
- 跟踪一次只读预览。[DataCite 请求](src/main/java/researchradar/DataCiteClient.java) · [JSON:API 解析器](src/main/java/researchradar/DataCiteResponseParser.java) · [预览记录](src/main/java/researchradar/DataCiteRecord.java) · [报告输出](src/main/java/researchradar/DataCiteScanCommand.java) · [合成响应](src/test/resources/datacite/first-page.json)
- 修改规则、预测重复扫描的结果，或学习如何区分单元测试与集成测试。[架构说明](docs/architecture.md) · [中文学习笔记](docs/learning-notes.md) · [固定响应](src/test/resources/zenodo/recent-page.json)
- 查阅字段规则、同输入对照和真实验收。[V0.1.3 开发审阅报告](docs/reports/V0.1.3.md) · [V0.1.2 关键词报告](docs/reports/V0.1.2.md) · [版本记录](CHANGELOG.md) · [协作约定](AGENTS.md)

每轮 Zenodo 扫描最多接收 250 条原始候选，DataCite 首页预览最多 25 条，多页预览最多 500 条。两个来源共用 18 个默认短语。扩大自定义词表可能带入仅在背景介绍中提到相关术语的记录，也可能使同一窗口更快达到页数预算。[词表与人工标注练习](docs/learning-notes.md)
