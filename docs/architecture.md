# Research Radar 架构

## V0.4.10.2 · 版本作用域和持久终态

- `DataAnalysisStore` 通过 `metadata_snapshot` 的候选组、来源、快照序号读取唯一平台目标。`DataPlatforms` 核对 Zenodo 记录号、具体 DOI 和标签，DataCite 固定入口只保留 DOI 响应和诊断。`Target.fromRecord` 的兼容读取保留模型 11 已存 JSON。
- 调查状态从有效 EDA → 文件 → 同资源清单取证。报告深链接额外补查准确 ID，避免受历史页影响。平台校验缺失或 GitHub 观察缺 SHA 时保留版本未知状态。
- `investigationScope` 集中清理切换版本时的 URL 选择。`ResearchEvidenceStore` 的目录提示与提交前复核共用版本匹配规则。旧报告显示其原归属，不能用来替代当前版本。
- 关联任务沿用 `relation_event`。任务中心通过原 UUID 读取持久事件，并将内容的成功、有限、失败与是否登记分别显示。 [开发报告](reports/V0.4.10.2.md)

## V0.4.10.1 · 独立阶段与证据归属

- `Investigation` 按资料种类渲染有限的阶段集合。地址中保留观察、文件、报告和任务键。前端验证论文分析报告的实际归属与 PDF 指纹后才允许跳页。
- `ResearchEvidenceStore` 在同一个只读可重复读事务内补查元数据、文件、清单、边与论文记录。显式选择经资源归属和版本校验，查不到的记录使预览失败。Hub 固定清单按仓库提交匹配元数据。明确的 arXiv 标记可推荐库中可定位的论文。
- `DataAnalysisStore` 用仓库与观察的组合键定位旧平台提交。`WebDataAnalysisController` 的固定清单分支仍走回环同源空 POST。文件缓存与已存分析继续按原表和原键访问。
- `WorkTasks` 与 `ScanConsole` 共享持久查询。浏览器会话只保留少量调查任务路标，恢复时查询原业务接口。未读到持久化结果时显示待核对。 [开发报告](reports/V0.4.10.1.md)

## V0.4.10 · 资源调查与状态恢复

- `Library` 使用三组既有分页 API。数据集候选号、arXiv 版本和仓库号保持独立业务身份，检索聚合只组织页面。
- 数据调查 URL 用 `dataJob` 记录已接纳的工作，用 `data` 定位已核对的持久结果。后台登记过期时用相同 UUID 读取所属对象的记录。论文的 `analysisJob` 与 `analysis` 区分进程工作和已保存报告，`page` 独立绑定原文。
- `ScanRun` 从提交时的有序历史映射候选号。`ScanConsole` 持久化明确的详情链接，旧账本条目可回到检索。
- 科研评价的全局文献是人工选项，资源关系中的论文及本地 EDA 优先展示。模板 `research-opportunity-2` 描述 `known`、`missing` 与整体可行性的约束，确认及校验保留原边界。旧报告和失败记录沿既有格式读取。
- 新版 Web JAR 延用 PostgreSQL 模型 11 和同源 HTTP 安全边界。 [产品审计](reports/V0.4.10-product-audit.md)

## V0.4.9.1 · 本地个人科研知识库

1. `KnowledgeTarget` 按类型解析并验证既有资料。规范业务键决定内部链接，生成列将固定键映射至论文、快照、仓库或报告外键。标题只作展示。
2. `KnowledgeStore` 在短事务内管理收藏、标签、项目、个人选题和笔记。项目到成果及收藏到标签使用连接表，笔记至多连接一个对象。项目删除时资料连接清理，个人笔记解除关联后仍可在「笔记」查阅。
3. 个人选题由原评价 UUID 与零基位置唯一确定，原评价及指纹保留。编辑状态时先锁选题行，状态变更与原因共用事务。
4. `WebKnowledgeController` 仅在精确的编辑路径接收有界 JSON。独立 GET 提供分页、报告定位和导出。Markdown 屏蔽原始 HTML 与图片网络加载，导出的动态文本写入字面块。 [模型 11 SQL](../src/main/resources/researchradar/db/knowledge.sql) · [开发报告](reports/V0.4.9.1.md)

## V0.4.9 · 手动扫描与持久范围

1. Web 的 GET 预览和 CLI 复用 `ScanPlan`。各适配器生成实际首请求参数。词表、窗口、时区、指纹、预算和策略版本组成冻结计划。Web 的确认是带既有控制头的空 POST，路径只含预览 UUID。
2. `ScanConsoleStore` 的模型 10 账本保存计划及五个以内的有序来源步骤。接纳会话使用 schema 级和任务级咨询锁，平台等待阶段没有数据库事务。任务状态由各步确认结果聚合，不用来推断历史覆盖。
3. `ScanConsole` 顺序调用来源，发请求前登记实际开始时刻与原运行标识。Zenodo 和 DataCite 共用旧 DOI 合并与简报事务。arXiv 与仓库复用原事件及观察表。新账本保存各自覆盖和增量分类。老双源入口仍执行原来的共同提交。
4. `ScanAdmission` 让同一工作台的旧入口与统一入口共享一个位置。CLI 统一入口与 Web 统一入口竞争相同 schema 会话锁。已有分模块 CLI 继续按原事务协调。重启读回时，失去会话锁的在途步骤转为待确认，等待步骤始终保留未扫描证据。
5. 工作台的 TanStack Query 轮询来源状态，结果提供原编号与业务列表链接。手动补采回填原 UTC 边界，仍须走预览与确认。 [模型 10 SQL](../src/main/resources/researchradar/db/scan-console.sql) · [开发报告](reports/V0.4.9.md)

## V0.4.8 · 证据、推理、校验及历史

1. `ResearchEvidenceStore` 在 PostgreSQL 可重复读事务读取一个版本的元数据及用户勾选的证据。文件报告按资源键、文件主键、清单版本及 SHA-256 核对。论文分析保留原快照及引文状态。Viewer 的平台缓存独立于仓库修订。关联继续使用双向视图，声明主体和核验状态分别保留。
2. `ResearchEvidence` 白名单投影保留字段及聚合。按选择顺序生成 E001 等编号，将序列化 UTF-8 字节及 SHA-256 固定为不可变值。未经绑定的手工文件只在独立的数据范围内使用。
3. `ResearchJobs` 预览绑定 `ProviderRegistry` 的不可变 `Choice`，并颁发十分钟一次性确认编号。处理空 POST 时复核模型与账户选择，取得和 `AnalysisJobs` 共用的 `Semaphore(1)`，提交输入历史，再由后台线程发送一次。失败、超时和结构非法均可登记。
4. `ResearchEvaluation` 核对资源、版本、指纹及输出形状。每条 RQ 的本地文件字段逐项匹配，事实使用 JSON Pointer 引用聚合值。可行性还需核对分析单位、混杂与抽样设计。
5. `ResearchOpportunityStore` 在短事务中追加模型 9 历史。重启后的历史保留证据文本和输出，任务状态表明完成或待确认。Web 使用原有本机 API 边界与 React 文本渲染。[模型 SQL](../src/main/resources/researchradar/db/research-opportunities.sql) · [开发与验收报告](reports/V0.4.8.md)

## V0.4.7 · 版本文件、私有缓存与 EDA

1. `WebDataAnalysisController` 从详情页的内部编号和已保存证据接受显式操作。空 POST 经过既有回环、Host、Origin、控制头和写开关校验。一个进程只接纳一个数据分析任务，获取或分析期间不占用数据库事务。
2. `DataAnalysisStore` 按候选末期快照或仓库观察读取平台身份。`DataPlatforms` 以这些标识构造固定官方请求。Zenodo 核对具体记录 DOI，GitHub 核对数字 ID、commit 和 tree，Hub 对应仓库内部 ID 和 revision。每页记录 URL、时间、HTTP 状态、响应 SHA-256、Link 及正文。Viewer 以独立证据记录平台版本限制。
3. `DataFiles` 将单个下载或手工文件复制到私有临时路径，核对字节数、平台校验及本地 SHA-256，通过同目录文件系统的原子移动发布到缓存。分析之前从缓存复制并重新校验。Git 模式和 LFS 指针对数据文件选择施加限制。
4. `DuckDataProfile` 子进程清空环境并使用固定 SQL 调用 CSV、JSON、Parquet 读取器。DuckDB 会话限制外部路径、扩展、线程、内存和临时溢写。多读取的第一行用来区分完整文件与顺序前缀。JVM 超时由父进程终止，分析失败和有限范围均有独立状态。
5. 模型 8 的 `data_inspection` 保存平台请求，`data_file` 保存文件清单编号、获取方式和缓存身份，`data_profile` 保存每次分析。复合外键保持资源归属。清单、文件与分析可以独立回读，Web 用 React 文本元素展示字段、值和原始响应。[模型 SQL](../src/main/resources/researchradar/db/dataset-analysis.sql) · [分析入口](../src/main/java/researchradar/DuckDataProfile.java)

## V0.4.6 · 科研关联及证据事务

1. `WebRelationController` 接收三类详情身份、证据编号或文献查询。所有写入共用现有本机过滤器和一个关联后台任务位置。
2. `RelationSources` 以只读可重复读事务取得当前数据集时期、仓库观察或指定论文版本。PDF 页只通过论文号、版本、哈希组成的外键读取。独立页或字段送入 `RelationEvidence`，由 `RelationIdentity` 规范化标识。
3. 用户请求联网时，`RelationLookup` 访问固定平台。arXiv 使用已有文件锁，其他平台各自维护间隔和冷却。请求完成后才开始写入。过滤器拒绝 POST 查询参数及正文，文献输入在安全编码的路径段中传输。
4. `RelationStore` 用来源和完整证据计算指纹，在一笔事务内追加边及本轮事件。边索引支持按起点读出边，也可按终点标识反查同一条边。旧快照保留，核验结果可按任务 UUID 读回。
5. `RelationPanel` 复用在三个详情页中。目标是无版本 arXiv 标识时，链接使用精确基础编号筛选论文列表，由用户决定打开哪个版本。GitHub 数字 ID 冲突时取消精确导航。

## V0.4.5 · 资源采集和事务边界

`Main` 和 `WebResourceController` 将来源交给 `ResourceStore.scan`。仓库先核实关系模型，再释放连接。`ResourceScanner` 固定时间窗和一份词表，由 `ResourceSource` 构造查询。`ResourceHttp` 为整轮估算剩余时间，只从下一页链接采纳页号或游标。`ResourceRecord` 对访问状态、仓库身份、时间和返回字段做本地检查。各适配器共用 Java 21 HttpClient 和 Jackson，继续使用现有 JDBC 与 React 栈。

采集结束后，仓库独立打开写事务。数据库咨询锁以项目 schema 和来源为键，使同一来源的历史比较串行执行。GitHub 采用数字仓库 ID，Hub 采用仓库路径。相同身份在同轮内只产生一条观察，匹配原因集合能保留多个词、查询模式和位置。不同轮次逐次保留完整快照，包括相同快照的再次观察。事务内更新 `resource_identity` 的最新投影，向 `resource_observation` 追加记录，同时写入 `resource_run` 事件。网络采集失败时只保存失败事件；数据库事务失败则由连接回滚，提交确认丢失时通过运行号核对。

`GET /api/v1/resources` 在只读、可重复读事务内检索和分页，详情 `GET /api/v1/resources/{id}` 每页返回十次观察。两个来源共用工作台中的一个异步任务位置。运行状态和最近二十次事件由 `GET /api/v1/resource-scans` 返回。提交入口分别为 `POST /api/v1/resource-scans/github` 和 `POST /api/v1/resource-scans/huggingface`，沿用回环、Host、Origin、写入开关、自定义头及空正文检查。[资源控制器](../src/main/java/researchradar/WebResourceController.java) · [模型 6 DDL](../src/main/resources/researchradar/db/resources.sql)

## V0.4.4.3 · 本地服务与完整输入

`WebApplication` 在启动时将两个 `LocalProvider` 实例注入既有注册表。后端环境变量确定地址与可选认证，默认服务继续为 ChatGPT。`LocalEndpoint` 验证规范 IPv4 回环、显式端口和固定路径，`PlanHttp.local` 在发送前将请求方法、目标及凭据归属再核对一次。专用 Java HTTP 客户端选择 `NO_PROXY` 并关闭重定向。云端客户端保留原有官方 HTTPS 验证。

`Choice` 带有目标、协议、模型、配置修订与选择代次。接纳任务时验证指纹，工作线程按照这份选择找到最初的适配器。Ollama 的 `OllamaStream` 读取逐行 JSON，只收集最终回答；vLLM 沿用 `ResponsesStream`。两者将真实终止标记与计数交给 `AnalysisJobs`。随后由 `PaperAnalysis` 检查结构、论文版本、输入哈希、页码和引文。模型 5 的 `AnalysisHistory` 显式写入 Ollama 或 vLLM，库内原有云端记录继续按原值回读。

本地适配器先检查原始指令与材料的 UTF-8 字节，再限制整个请求体。服务端负责用自身分词器检查实际窗口。Ollama 采用 `truncate:false` 和 `shift:false`，vLLM 采用 `truncation:"disabled"`。任何拒绝都交给用户选择较小页范围。客户端没有截取论文的路径。[本地适配器](../src/main/java/researchradar/LocalProvider.java) · [回环访问边界](../src/main/java/researchradar/LocalEndpoint.java) · [Ollama 终止事件](../src/main/java/researchradar/OllamaStream.java)

## V0.4.4.2 · 服务商、确认与科研证据

`WebApplication` 构造默认会员适配器和两个独立的 API Key 适配器，再将它们注入 `ProviderRegistry`。设置页只提交枚举值或本次目录的序号。目录票据与凭据修订绑定，后端从该目录取回模型。React 端可读认证状态、限额和计费说明。两个 Key 在 Web 进程启动时分别读取，解析 PDF 的子进程排除这两个变量。

一次确认经过以下对象。

1. `PlanSession` 从本机 OAuth 仓库取得当前注册修订。每个 `ApiKeyProvider` 实例在启动时为自己的环境配置分配随机修订。用户身份、令牌和密钥不参与 URL 构造。
2. `Choice` 包含服务商、修订、型号、目录报告的模型限制以及当前选择代次。设置接口给页面的指纹只绑定这些选择中的身份信息。切换服务商、更新目录或者重新选模型都会刷新代次。
3. `AnalysisJobs.start` 比较确认指纹，用同一份选择登记历史并交给工作线程。处理用户下一次切换时，已接纳的工作仍按快照中的服务商分派。适配器分别构造目录请求与推理参数，`PlanHttp` 校验带 Bearer 的请求方法和固定地址，关闭重定向并限制整次交换。
4. `ResponsesStream` 只拼接答案增量。失败事件可提供已消耗的计数，断流会留下未知项。成功事件交给 `PaperAnalysis` 做结构与引文校验。模型 5 的 `paper_analysis.provider` 与请求模型一起显式写入，回读、导出均取同一记录。

模型名称可以相同。比如切换前后的 `fixture-model` 在浏览器测试中由两种不同的凭据调用，其响应模型、用量与报告可以按实际服务商回溯。[服务商配置](../src/main/java/researchradar/ProviderId.java) · [选择与分派](../src/main/java/researchradar/ProviderRegistry.java) · [历史写入](../src/main/java/researchradar/AnalysisHistory.java)

## V0.4.4.1 · 从传输证据追到业务终态

Java 先在 `PlanHttp` 内开启覆盖响应正文的截止计时器。`PlanResponseError` 对 HTTP 拒绝最多读取 16 KiB，仅从结构化字段选择预定义恢复提示。`ChatGptProvider` 对流内错误使用同一套解释。真实连接返回过省略媒体类型的 HTTP 200。对此只在同一输入流中检查有限的 SSE 字段前缀，复位后交给原有事件解析器；成功仍要求实收文本增量和完整的 `response.completed`。

`AnalysisJobs.Task` 在内存中发布本次任务的耗时、推理请求数、终止事件、实际模型和已报告用量。已完成推理即使后来输出校验失败，也可保留完成事件；数据库继续采用模型 5 的分析历史。页面与 Markdown 共用 `evidenceSummary`，从已存的逐条校验记录生成计数。[传输错误分类](../src/main/java/researchradar/PlanResponseError.java) · [任务终态](../src/main/java/researchradar/AnalysisJobs.java)

## V0.4.4 · 账户、推理与科研证据

`PlanSession` 在 Java 后端创建单次回环监听器，启动系统浏览器，以签发的客户端 ID 换取凭据。`OidcIdentity` 校验 OpenAI JWKS 签名、账户声明和本轮 nonce。`PlanVault` 先取 JVM 许可和文件锁，再读取一份凭据、必要时刷新并做同目录原子替换。一次安装只连接一个注册，断开后可注册另一工作区。

`LlmProvider.Choice` 将模型与选中时的账户注册绑定。`ChatGptProvider` 使用受权目录中的 slug，消费 SSE 文本事件。每次推理至多发送一个 Responses 请求，序列化请求上限 400,000 字节，响应流上限 2,000,000 字节，推理传输时限 120 秒。实际模型与用量从完成事件读取。

`WebAnalysisController` 通过现有回环过滤器接收空正文 POST。目录索引绑定到一次目录快照，页范围是受检的整数路径。控制器登记任务后返回 HTTP 202。`AnalysisJobs` 在自己的单线程执行器中准备输入、调用提供商和校验。HTTP 与数据库提交分期完成，正常关闭会中断工作线程。

`FullTextStore.analysisInput` 在一次只读事务中读取精确版本、核对 PDF 并查询范围内全部物理页。`PaperAnalysis` 将同一输入字符串用于 SHA-256 和模型调用。模型回传任务输入身份，各个栏目须齐全。没有匹配原文的引述保留「引文未核实」。历史快照可还原当时的摘要或各页文字。

`AnalysisHistory` 在三个短事务中分别登记任务、输入和终态。网络期间无需占用数据库连接。进程被终止可能留下待确认记录，调用者可按 ID 查看输入与当前状态。后续提供商实现目录、选择和推理接口，注册及账户管理由其独立适配器处理。[分析表](../src/main/resources/researchradar/db/analysis.sql) · [控制器](../src/main/java/researchradar/WebAnalysisController.java)

## V0.4.3 · 版本、文件和页证据

`WebFullTextController` 从路径获取基础编号与版本，公共过滤器检查本机写权限。控制器读取 `paper_version` 指定行，由 `ArxivPaper` 校验平台原始 PDF 链接。通过校验后才接纳到单线程执行器中。GET 能在模型 3 读取旧版本摘要，模型 4 增加缓存证据和页正文。

`FullTextStore.fetch` 打开该版本的 PostgreSQL 事务咨询锁。相同 schema 的两个进程不能同时发布同一版本。已有登记先核对本地文件名、大小和 SHA-256。首次获取时 `PdfCache` 使用共享 arXiv 锁访问 `export.arxiv.org`，拒绝重定向，流式写同目录临时文件。获取完成后先计算哈希，再交给解析子进程，返回时复核哈希。

`PdfExtraction` 使用 PDFBox 的严格 PDFParser 和 PDFTextStripper，通过文件传给父进程按物理页排序的列表。父进程用硬链接将临时文件发布到固定目录，目标已存在会报冲突。事务保存摘要和全部页后才提交。进程崩溃可能留下未登记 PDF 或临时文件。再次运行会识别最终位置的孤立文件，停止处理，保留证据。临时文件名以 `.processing-` 开头，正常异常返回均清理，强制终止后应停写并核对后清理。

`paper_fulltext(base_id,version)` 引用 `paper_version`。页表的外键同时引用基础编号、版本、sha256。Java 调用 `FullTextStore.page(id,version,n)` 会核对文件并返回页码、哈希、解析器及原始文字，后续分析可以凭这些字段引用证据。[关系表定义](../src/main/resources/researchradar/db/fulltext.sql) · [全文仓库](../src/main/java/researchradar/FullTextStore.java)

## V0.4.2.1 · 覆盖、互斥和可信版本地址

`ArxivScan.collectPages` 根据已核对的偏移读取下一页；正式读取器将每次 GET（含重试）交给同一个 RequestBudget。公开的每页总数是观察值。完整覆盖要求已核对位置达到平台总数、身份无重叠、分页信号一致。若第三页出错，前两页的计数仍会进入失败事件，论文事务只在完整采集或正常限额停止后保存版本。单轮预算为 25 × 12，保留三分钟的来源时限。

`ArxivAccess` 的进程许可先于固定锁文件通道打开；从文件锁、文件通道到进程许可依次释放。首请求也要等待，其他 JVM 刚结束时仍遵守同一节流规则。后续如新增 arXiv 请求，可在相同锁和等待协议下复用该边界。[访问边界](../src/main/java/researchradar/ArxivAccess.java)

库内模型仍为 3。元数据保留平台原始 pdfUrl；读出 ArxivPaper 时从基础编号和整数版本生成经验证的地址投影。前端将旧链接作为文本，只有服务端验证的版本目标可点击。PaperStore 在既有表锁内读取每个基础编号的批前最高版本，与本轮新见版本比较；对已存在版本用 JSONB 值比较区分重复确认和字段变化。新事件追加逐版本明细，旧事件按原字段读取。

## V0.4.2 · 一次论文扫描的读写路径

浏览器通过同源过滤器向 `WebPaperController` 提交空 POST；CLI 从 `Main` 调用同一个 `PaperStore.scan`。仓库先短连接检查模型。采集器一次读取词表和窗口，在用户目录的文件锁内逐页获取 Atom，随后释放网络许可。限速在每次 HTTP 尝试之前执行，覆盖首页、翻页和临时错误重试。请求证据和论文版本一起传给仓库。[扫描器](../src/main/java/researchradar/ArxivScan.java)

| 表 | 身份与职责 |
| --- | --- |
| paper | 无版本后缀的 arXiv ID 唯一，首次和最近发现来自本机观察时钟 |
| paper_version | 基础 ID 与整数版本联合主键。JSONB 保存这一版的题名、摘要、按序署名、类别、日期、链接和可选出版字段 |
| paper_run | UUID 唯一，本轮窗口、实际请求、逐页总数、已解析与入选数、互斥身份统计及具体发现 |

到达写库阶段才获取论文表写许可，串行判断本轮首次入库、观察过的基础 ID 的新版本、已收录版本。查到同编号 v1 和 v2 时，列表展示库内最高版本。版本数组保留实际观察到的编号。重复观察更新发现时间，同版补充的 DOI 和出版信息可刷新。数据库任一约束失败，整笔事务回滚。采集中途失败只提交一条失败证据。数据集的候选、运行事件、简报和锁协议由原模块负责。[建表 SQL](../src/main/resources/researchradar/db/papers.sql) · [论文仓库](../src/main/java/researchradar/PaperStore.java)

GET 列表在只读可重复读事务内执行计数和分页。类别按当前版本的完整数组匹配，标题和摘要分别比较，时间相同以基础 ID 决定次序。浏览器保留查询串、轮询当前论文任务，在运行记录变化后重新获取检索结果。[论文页](../frontend/src/pages/Papers.tsx)

## V0.4.1 · 从查阅意图到数据库快照

`Candidates` 保存正在编辑的词，URL 保存已提交查询。分页、渠道、排序和容量共用一次参数合并。新词使旧结果的页号失效。列表详情链接携带查询串，返回链接固定指向候选路由。整页重载经同一标签页的一次性暂存恢复已确认文字。观察时期状态由来源组件持有，以空值表示跟随，以零基编号表示固定。来源重新取数后，读者的选择仍然有效。[页面](../frontend/src/pages/Candidates.tsx) · [重载入口](../frontend/src/searchReload.ts)

候选 SQL 先按整组时间排序、分页，再从页内组取全部渠道、来源总数和代表快照的 landingPage。建档 DOI、最近标题及其定位保持原有语义。JDBC 映射数组与可空地址，经 WebDto 和运行时解码进入列表。展开标题依据即可与详情复核。整个列表请求沿用同一个只读事务。[分页 SQL](../src/main/resources/researchradar/db/candidate-page.sql) · [JDBC 投影](../src/main/java/researchradar/WebRepository.java)

查询失效刷新活动订阅，非活动键标记为陈旧。时限与订阅取消信号共同控制 Fetch，从取响应头到读完正文使用同一个预算。写操作超时后可以从现有任务和已提交事件核对。简报正文由同一查询供阅读、复制和下载，渲染层没有写库能力。每日脚本的后端参数只影响传给 Main 的命令，沿用已有存储接口及事务。[查询与请求](../frontend/src/api/client.ts) · [简报](../frontend/src/pages/Runs.tsx) · [每日入口](../scripts/run-daily.sh)

## V0.4.0 · 从地址栏到历史证据

```mermaid
flowchart LR
  Browser[浏览器地址和受控输入] --> Router[React Router]
  Router --> Page[页面组件]
  Page --> Query[TanStack Query]
  Query --> Fetch[Fetch 与响应校验]
  Fetch --> Filter[本机请求过滤器]
  Filter --> MVC[Spring MVC]
  Filter --> Assets[Web JAR 内的静态资源]
  MVC --> DB[(PostgreSQL 模型 2)]
  MVC --> Task[内存任务登记簿]
  Task --> Scan[双源采集与提交]
  Scan --> DB
```

页面组件通过组合复用导航、分页、证据视图和错误提示。React 根据 Props 和查询结果生成界面，Java 对象继续负责分页预算、身份判断、事务与发布。浏览器的每个查询键包含资源和参数，查询函数把取消信号传给 Fetch。提交动作独立使用 Mutation。导航外壳发现新终态后使候选、运行和就绪查询失效，仍在屏幕上的订阅重新读取数据库。

候选详情沿 source → period → snapshot 引用展示证据。最近新增列表取事件 changes 中 added 成员；提交时各新组按遍历顺序追加，首个新组序号等于 total 减 added。只有计数与完整新增清单相符时，界面才据此生成详情链接。简报展示与恢复都使用同一个 Run ID。所有排序、匹配、判重、历史比较和文件核验均由 Java 和数据库执行。

Maven 在 generate-resources 执行 npm ci、严格类型检查和 Vite build。复制到类路径后，Spring Boot 打包 Web 制品；Shade 排除 workbench 目录和 Web 类。WebWorkbench 显式登记 SPA 路径，只映射类路径 assets 子目录。未知 API 保留原错误行为。[页面与端点对照](reports/V0.4.0.md)

## V0.3.3 · 前端查询与简报恢复

Tomcat 收到请求后，Spring Boot 注册的 WebLocalRequestFilter 先检查实际连接、Host 和可选 Origin。POST 在同一处额外校验写开关、控制头和空请求。过滤器通过后 DispatcherServlet 才选择控制器，未通过直接返回固定 JSON。启动时检查监听地址和代理头策略，读写使用相同信任边界。

| 前端操作 | 业务对象与数据流 | 一致性范围 |
| --- | --- | --- |
| 查配置 | WebConfigController → SourcesScanCommand、KeywordConfig 与各业务预算常量 | 每个 GET 读一次有效词表，按字段构造 DTO |
| 查任务 | WebScanController → ScanTaskService.list | 同一对象锁下读取活跃快照与已完成索引，返回独立只读列表 |
| 翻运行列表 | WebController → WebService → WebRepository.page | 同一可重复读只读事务内计数、排序、分页，只投影原事件的窗口、时刻和计数 |
| 打开简报 | WebReportController → WebRepository.report | 参数化主键查询只取 markdown；响应为 UTF-8 文本 |
| 恢复简报 | WebReportController → PostgresHistoryStore → RunLedger.recover | 独立自动提交连接检查模型与导入状态，文件字节核验完成后登记 published |

恢复横跨文件系统和数据库。进程可能在公布完整文件后失去数据库连接。下一次恢复会从事件取得同一原文，识别并复用已完整发布的文件，然后重新确认发布。候选组、快照、观察时期和不可变运行事件均不需要重写。[接口与故障响应](reports/V0.3.3.md)

## V0.3.2 · 单实例扫描任务与提交证据

WebScanController 负责接纳校验、HTTP 状态和 Location。ScanTaskService 负责独占资格、调度、内存快照索引和生命周期。WebApplication 组装固定的 SourcesScanCommand 与 PostgreSQL 后端。CLI 仍使用 run 创建运行对象；Web 在接纳时创建对象，两个入口都进入 execute。ScanRun 在来源完成、开始存储、已知提交、发布及结束时发布 ScanStatus。异常文本只在 CLI 的既有诊断路径中使用，Web 日志和 DTO 使用阶段及受控来源诊断。

~~~text
POST → 校验本机写入 → 锁内创建 Run ID 并提交工作 → 202 + Location
工作线程 → 数据库前置检查 → 词表和窗口 → 双源有界分页
        → 状态行锁内提交历史、scan_run 与 Markdown → 简报发布 → JSON 运行日志
GET /scans/{id} → 本进程登记簿
GET /runs/{id}  → PostgreSQL 只读事务
~~~

任务的整份快照通过 volatile 引用发布，各来源在结束时复制计数。短临界区以内处理检查、替换活跃记录、按完成顺序归档与淘汰；HTTP、数据库和文件等待都发生在锁外。存储返回时立即记录比较计数，独立跟踪后续简报及日志。两个文件均写完才是完整成功。工作进程停止接受任务后，最多等待两秒，发送中断后再等两秒；仍未取得的提交结果由数据库事件核对。

关系模型仍为 2。两个 Web 实例各有自己的线程和登记簿，CLI 也可以同时采集；跨进程的一致性由原有事务、状态行锁和 Run ID 唯一约束维持。内存保留上限与数据库运行历史的保存期彼此独立。[状态字段、故障注入和 HTTP 证据](reports/V0.3.2.md)

## V0.3.1 · 一页候选的入选条件与展示依据

`WebController` 用多值参数表识别重复键。服务把查询交给不可变的 `WebCandidateQuery` 校验，排序枚举只暴露三段固定 SQL。数据值走 JDBC 占位符。查询仓库在启动时读入两个 SQL 资源，共享的 `eligible` 从每个组号出发，通过相关 `EXISTS` 检查渠道与末期元数据。计数读取这组组号，列表在同一事务中使用相同资源和绑定值。[查询对象](../src/main/java/researchradar/WebCandidateQuery.java) · [公共条件](../src/main/resources/researchradar/db/candidate-filter.sql)

`ranked` 为入选组取最早和最近的完整时刻，`page` 按白名单顺序截取组号。页内再连接建档快照、来源计数和最近标题证据。对合法历史，同一来源的时期时刻单调不减，故先按 lastSeen 降序、再按来源号升序和时期号降序，可在并列时取到选中来源的末期。该期最小引用号定位唯一展示快照。外层再次声明顺序，以保证连接后的 HTTP 项目顺序。来源筛选只决定组是否进入结果。[分页 SQL](../src/main/resources/researchradar/db/candidate-page.sql) · [HTTP 集成测试](../src/test/java/researchradar/WebJarIT.java)

## V0.3.0 · 从一个 GET 到一次数据库快照

`WebApplication` 在独立 JVM 中启动 Tomcat 和 Spring MVC。MVC 根据请求路径选择 `WebController` 方法。控制器把 HTTP 参数交给 `WebService`，服务校验页号、组织领域证据，请求 `WebRepository` 打开专用连接。每个请求从设置 JDBC readOnly 和 REPEATABLE READ 开始，在同一事务内检查导入状态并读取数据，随后关闭连接。分页总数与本页记录因此共享一个数据库快照。连续两个 HTTP 请求各有自己的事务，写者可以在其间追加新组或登记发布。[入口](../src/main/java/researchradar/WebApplication.java) · [查询仓库](../src/main/java/researchradar/WebRepository.java)

| 查询 | 成本与选择依据 |
| --- | --- |
| 就绪 | 检查模型与导入状态，再用 LIMIT 0 核验读取所需的表和列。内容的全面校验由严格详情读取承担 |
| 候选页 | 先按主键截取本页组号，只为这些组取首来源首快照的题名与 DOI，按秒和纳秒成对取得时间极值。sourceCount 计算不同渠道和原始 ID 的组合 |
| 候选详情 | 复用严格全库重组，检查七类位置、来源声明及时间和快照引用。选出与该组来源或组键相关的多键冲突 |
| 运行页与详情 | 列表仅投影标识和发布标记，详情再按主键读取该事件。文件的核验与发布继续使用 CLI |
| JSON 边界 | `WebDto` 定义 HTTP 层字段。已有存档中的快照、身份、声明及事件转换为普通 JSON 值交给 Jackson 3。Jackson 2 私有映射器继续负责历史 v2 严格编解码 |

Web 包的 Bean 仅包含读取链路及框架组件。仓库沿用原有回环连接参数和 schema 校验。数据库启动、升级、导入、扫描和简报恢复均需从相应 CLI 入口执行。[分页 SQL](../src/main/resources/researchradar/db/candidate-page.sql) · [DTO](../src/main/java/researchradar/WebDto.java) · [错误映射](../src/main/java/researchradar/WebErrors.java)

## V0.2.2 · 一次数据库提交与一次文件发布

`SourcesScanCommand` 在网络阶段收齐两个来源的证据。随后 `HistoryRepository.save` 接收同一批次、时钟、ScanRun 与 ScanWindow。PostgresHistoryStore 将连接交给 HistoryDatabase，使用 READ COMMITTED 和状态行锁串行比较。取得观察时刻后，HistoryRows 写增量，RunLedger 把本次计数、变化组、分页证据和原始 Markdown 插入 scan_run。回读同时核对事件 JSON 树、原文、初始发布状态及完整候选历史。异常使同一事务内的写入全部回滚。[事务](../src/main/java/researchradar/HistoryDatabase.java) · [事件及发布](../src/main/java/researchradar/RunLedger.java)

| 边界 | 可核对的证据 |
| --- | --- |
| 历史事务提交前 | 外部会话看不到该事件。写入或核验失败时，候选增量和事件一起回滚 |
| COMMIT 确认丢失 | 日志保留 Run ID 和不确定状态。独立会话查到该 ID 即证明事务已提交，并能读出原计数 |
| 历史已提交 | 同一行保存待发布内容。首次发布和手工恢复共用 RunLedger.recover |
| 文件创建完成 | 文件名含 Run ID。通过临时文件与同目录硬链接公布完整字节，已有同名目标进入内容比较 |
| 字节核验完成 | 数据库单独登记 published。该步失败或 JVM 终止后，恢复仍检查文件，并可补记状态 |

单表合并了事件和待发布内容，因为当前每轮只有一份原始简报。主键拒绝重复 Run ID，触发器保护已提交的标识、JSON 与 Markdown。仅新增和证据变化组保存本轮成员与变化来源；普通重复观察汇总到计数。候选的完整时期和快照仍由八张历史表维护。初始化与升级共用运行表 DDL；升级取状态表排他锁，以便替换版本约束。[运行表](../src/main/resources/researchradar/db/runs.sql) · [版本 1 测试基线](../src/test/resources/researchradar/db/schema-v1.sql)

## V0.2.1 正式双源扫描如何提交到数据库

`Main` 按命令选择 `HistoryRepository`。接口的 `load` 面向完整读取，`save` 接受同一份分组和运行时钟。文件实现用既有锁与原子替换。PostgresHistoryStore 在调用时打开一条本机 JDBC 连接，HistoryDatabase 管理事务，HistoryRows 按父子依赖写行。ScanRun 显式接收运行产物目录和命令名，因此数据库后端可以独立于历史 JSON 所在目录工作。[接口](../src/main/java/researchradar/HistoryRepository.java) · [连接生命周期](../src/main/java/researchradar/PostgresHistoryStore.java)

| 顺序 | 读写边界 |
| --- | --- |
| 两端采集、过滤、分组 | 复用原流程。配置错误或任一来源失败时只发布运行诊断 |
| 开启事务并锁定 migration_state | 使用 READ COMMITTED 和 SELECT FOR UPDATE。等待前一事务后，下一条 SELECT 读取最新历史。导入标志必须为真 |
| 读取和比较 | read.sql 同一快照检查七类物理位置并重建有序值。Java 构造器检查引用和领域约束，比较器按锁内时钟决定变化 |
| 写入和回读 | 按新旧列表的边界追加组、来源、快照、时期、引用和声明，原末期确认时间变化时按主键更新一行。全量预期历史与数据库回读同时比较领域值与序列化树 |
| 提交与报告 | 收到 COMMIT 成功确认后，使用同一次比较的明细和计数生成 Markdown 及运行 JSON。若客户端失去确认，报告不确定并保留空计数。文件失败无法撤销已提交内容 |

每层位置有非负和唯一约束；在各自父坐标下，非空集合必须满足 `count(*) = max(position)::bigint + 1`。SQL 在聚合原始行时一并返回首个有缺口的层。时期内的引用集合如 `[2]` 合法，其引用目标的存在和来源由复合外键保证。模型仍使用原有主键和版本，V0.2.0 的迁移目标可以直接使用。[读查询](../src/main/resources/researchradar/db/read.sql) · [行写入](../src/main/java/researchradar/HistoryRows.java)

## V0.2.0 从历史副本到数据库

`Main → DatabaseCommand → CandidateHistoryStore.load(false) → HistoryDatabase.importHistory → HistoryRows`。命令适配器管理连接和退出状态，文件读取器承担 UTF-8、重复键、类型和领域约束校验。仓库管理事务，行映射器只负责编码。这个组合允许扫描流程继续调用同一个 JSON 存储。两个列表入口复用同一个报告类，可以逐字节比较输出。

```mermaid
erDiagram
    candidate_group ||--|{ source_evidence : contains
    source_evidence ||--|{ metadata_snapshot : describes
    source_evidence ||--|{ observation_period : observes
    observation_period ||--|{ period_snapshot : references
    metadata_snapshot ||--|{ period_snapshot : appears_in
    source_claim ||--|{ claim_identity : asserts
```

`legacy_record` 独立保留六字段。声明与候选通过类型化身份值在领域层核对，允许声明引用未收录身份。`migration_state` 的唯一行存格式号和导入标志，空历史也能与新初始化的库区分。初始化时使用事务级咨询锁，建立状态行后，导入者使用行锁串行比较目标。相同历史只读核对，不同内容在写入前报冲突。

每级列表的零基位置构成主键或复合主键。快照与时期共享来源坐标，关联行同时受两条复合外键保护。SQL 在每层聚合中按位置排序，读取各表使用同一个 SELECT 的一致性快照。候选身份和复杂元数据用 JSONB，时间段两端各用 bigint 秒与 integer 纳秒。数据库重组的对象再次经过 v2 领域校验，提交前额外核对 JSON 树，覆盖 Java URI 相等规则忽略的原始拼写差异。[建表语句](../src/main/resources/researchradar/db/schema.sql) · [回读查询](../src/main/resources/researchradar/db/read.sql) · [事务代码](../src/main/java/researchradar/HistoryDatabase.java)

## V0.1.8 正式扫描的三个文件边界

`Main → SourcesScanCommand → CandidateHistoryStore.save → ScanRun.publish → ScanRun.finish`。预览与正式命令共用采集流程。正式命令在读取配置前建立运行标识，给每个来源预置「未执行」。来源返回的值携带实发页数、尝试和重试、核验记录数、分页状态和错误。控制台、简报、JSON 直接使用领域对象。少于两个成功来源时只完成诊断。

| 到达的步骤 | 可见的业务结果 | 最终记录 |
| --- | --- | --- |
| 配置或请求失败 | 原历史保留 | 实际来源状态、未提交，计数为 null |
| 两端成功，历史写失败 | 原历史保留 | 存储失败，计数为 null |
| 历史提交成功，简报发布失败 | 历史及观察时间已前移 | 已提交、发布失败、本轮提交计数 |
| 简报也发布成功 | 同一比较结果生成的独立 Markdown | 已提交、已发布、简报相对路径 |
| 最后写运行记录失败 | 前面成功的文件仍然可读 | stderr 写明历史和简报状态，进程非零 |

历史继续使用原文件锁和同目录原子替换。日志和简报各在自己的目录暂存后移动到独有文件名。一次运行标识由 UTC 启动时刻与 UUID 组成。同一固定时钟下多次运行也拥有不同文件。进程被强制终止可能来不及生成最后一份日志。程序没有跨文件回滚或历史提交后自动补发原简报的协议。

比较器先查历史组，再决定是否纳入本轮比较。推荐身份按「首次、完全重复、证据变化」分类；未命中但实际取得的旧身份按「仅确认、证据变化」分类。两套统计都以身份组为单位。同组多个来源可各自发生变化，但只占一个组数。首次接触且未命中的身份沿用原冲突声明规则。DataCite 原始 ID 的大小写差异仍可形成额外来源证据，待数据库迁移时设计身份归并及既有引用转换。[比较器](../src/main/java/researchradar/HistoryComparison.java) · [运行日志](../src/main/java/researchradar/ScanRun.java) · [简报](../src/main/java/researchradar/ResearchBrief.java)

## 一次多源历史提交

1. `SourcesScanCommand` 沿用两个来源的分页、重试与窗口核验。在 `CandidateGroups` 收齐成功批次后，`result()` 固定身份组、全部观察、冲突、概念关系和统计。报告与比较器读取同一个对象。
2. 两端正常结束且选择保存时，`CandidateHistoryStore` 通过 `HistoryFiles` 取得 JVM 许可和相邻文件锁。此时加载的快照会包含前一个成功进程的提交。`HistoryComparison` 按推荐组、渠道与原始 ID 比较所有成员，维护元数据快照表和带 UTC 时间的状态序列。
3. Jackson 将新状态写到历史旁边的临时文件。关闭字符流、检查中断、原子替换目标后，`CandidateHistoryReport` 才取得这次提交对应的新增和变化明细。读取列表使用独立入口，能够在写入者暂存期间读取上一份完整文件。
4. `DatasetStore.StoredRecord` 保留 Properties 解码后的六字段原文。迁移时按照原始来源和 ID 判重，仅在显式调用时接触旧历史。旧证据与实时快照分别建模；列表用本次读到的身份声明计算关联，在出现冲突时能重新解释。

| JSON 字段 | 含义与约束 |
| --- | --- |
| `schemaVersion` | 整数 2，缺失或未知版本使操作失败 |
| `candidates[].identity` | 带类型的 DOI 键或本地联合键 |
| `sources[].local`、`snapshots` | 一个来源身份及其不同元数据快照，保留原文和嵌套列表 |
| `periods[]` | 各观察状态的首次、最近确认时间及在本来源快照表中的编号 |
| `claims[]` | 平台身份声称的键，保留已跟踪身份的矛盾和同轮冲突 |
| `legacy[]` | 带原始来源的旧六字段，无法追溯的时间在列表标明未知 |

组的首次发现取各来源最早时期的起点，最近发现取各来源最后时期的终点。每轮先按平台身份汇集元数据，同来源在同一轮收到多个快照时，每个不同值都能被引用；跨页重现及返回次序不改变这个集合。[比较算法](../src/main/java/researchradar/HistoryComparison.java) · [领域约束](../src/main/java/researchradar/CandidateHistory.java) · [原子发布](../src/main/java/researchradar/store/HistoryFiles.java)

## 一个 GET 的失败如何传到分页命令

1. `Main` 为本轮构造一个 `ScanWindow`。新命令可指定 UTC 截止点以重复诊断；来源预算从实际运行时开始计时。
2. `SourcesScanCommand` 为每个来源分别创建 `Pagination(maxPages)` 与 `RequestBudget`。前者判断是否应请求下一逻辑页，后者计算一次 GET 还可以等待多久。Zenodo 为 25 × 10，DataCite 为 25 × 20。DataCite 多页 URI 固定类型、排序、容量和 `disable-facets=true`。
3. 适配器组装一次 URI，把它交给预算对象。传输层在请求时限和来源剩余时限中取较小值；读取状态头后记下 HTTP 状态和 Retry-After。不可恢复的异常退出。允许重试的故障由 `TransientGetFailure` 携带原因，重试层等待一次再用原 URI 发 GET。
4. 只有完整响应才交给原解析器。成功页仅调用一次分页核验、匹配和候选追加。解析错误在重试循环之外。每个来源结束时从同一计数器输出耗时和逻辑页数，后者等于应用层尝试数减实际重试数。
5. 采集错误沿原有路径排除本批并尝试另一来源；中断信号会使整个采集循环停止。覆盖报告保留「仍有 next 且已见不同 ID 数等于精确总数」这个矛盾，即使后来探测到空末页也可追溯。

旧首页与 Zenodo 保存命令直接使用单次传输。多源分支才向客户端传入来源预算。两个入口共用原有 URI 构造、解析器和页级核验。[请求预算](../src/main/java/researchradar/RequestBudget.java) · [传输与状态分类](../src/main/java/researchradar/MetadataHttpClient.java) · [共享分页](../src/main/java/researchradar/Pagination.java)

## 双源多页预览的调用路径

`Main` 默认读取一次查询时钟。`SourcesScanCommand` 用一个 `KeywordConfig` 构造请求词表和匹配器，将同一窗口交给两个 `DatasetSource`。每个来源拥有独立分页状态和暂存列表。正常情况下，两端均已尝试之后输出组报告。若收到中断，只汇总已经成功的来源。

| 边界 | 职责 |
| --- | --- |
| `DatasetSource.fetchFirstPage` / `fetchPage` | 原方法维持首页容量。新增编号页方法返回 `NumberedPage`，携带已映射的 `SourcePage`、原始成员和下一页号 |
| `ZenodoSource` / `DataCiteSource` | 将平台参数及 JSON 转译为公共结果。DataCite 用 `page[number]`，后页继续发送 `sort=-created`，每次只访问构造器绑定的端点 |
| `PageNumbers` / `PageMembers` | 链接只贡献一个可核对的正整数；已排序的原始成员副本保留重数，被跳过的行也参与整页重放检查 |
| `Pagination` | 每个逻辑页消耗一个分页额度，综合页长、总数或下界及 next 决定继续、探测或结束。使用跨页不同 ID 与相容的精确总数衡量本次候选覆盖 |
| `CandidateGroups` | 每条有效发现连同匹配词进入相应的组；第二个映射记录每个来源身份声称过的键，列出冲突。每个成员仍持有完整的不可变候选对象 |

自然分页结束与数据覆盖有不同证据。例如跨页部分重叠时，原始条数可以达到平台总数，而已见不同 ID 仍然较少。总数漂移时报告逐页实收及观测到的总数。后页失败的批次停留在收集器内部，其他成功来源可独立输出并分组。[共享分页策略](../src/main/java/researchradar/Pagination.java) · [读命令](../src/main/java/researchradar/SourcesScanCommand.java) · [身份组](../src/main/java/researchradar/CandidateGroups.java)

## 双源预览的调用路径

~~~mermaid
flowchart TD
    M[Main 建立一次 ScanWindow] --> P[SourcePreviewCommand 加载一次 KeywordConfig]
    P --> I[DatasetSource.fetchFirstPage]
    I --> Z[ZenodoSource + ZenodoClient]
    I --> D[DataCiteSource + DataCiteClient]
    Z --> ZP[ZenodoDatasetParser 校验页、类型、ID 与窗口]
    D --> DP[DataCiteResponseParser 校验页并读取平台 DTO]
    ZP --> C[SourcePage 包含 DatasetCandidate 与逐条诊断]
    DP --> C
    C --> F[DatasetFilter 逐段匹配]
    F --> R[按来源输出并比较两个成功页的自身 DOI]
~~~

`Main` 负责组合对象。适配器知道客户端、平台字段和创建事件，命令只依赖 `DatasetSource`。接口的 `channel()` 提供类型化的渠道名及创建事件，失败时也可报告来源。`fetchFirstPage` 的返回类型固定为 `SourcePage`，业务代码可以直接读取每个 `DatasetCandidate`。平台数组在包内的 `MetadataPage` 完成映射后就不再向外传递。[接口](../src/main/java/researchradar/DatasetSource.java) · [适配器与统一报告](../src/main/java/researchradar/SourcePreviewCommand.java)

`ZenodoDatasetParser.readPage` 同时服务于旧分页保存与新首页预览。保存路径仍检查完整出版日、页面、分页页号和重放身份，新预览直接读取丰富元数据。`DataCiteResponseParser` 提供页级校验和已有 DOI 预览 DTO，适配器从同一个元素补读顶层 ID、版本标签及关系。两个旧命令继续使用自己的输出契约。新命令的构造参数只有两个来源和词表路径。[Zenodo 适配器](../src/main/java/researchradar/ZenodoSource.java) · [DataCite 适配器](../src/main/java/researchradar/DataCiteSource.java)

`DatasetCandidate` 用 `List.copyOf` 固定标题、描述和关系；页面 URI 与 UTC 时刻本身不可变。`SourcePage` 分开保存精确总数或下界、下一页信号、有序候选和跳过原因。逐条转换的输入要么产生一个候选，要么产生一个带原序号的诊断，因此实收数可以从两者长度计算。整页或网络故障以 `IOException` 交还给命令。完整字段表、日期分类和来源对照见本轮报告。[统一模型](../src/main/java/researchradar/DatasetCandidate.java) · [字段映射](reports/V0.1.5.md)

## DataCite 只读预览

两个来源共享一次匿名 GET 的传输、一个固定 UTC 窗口、一份词表和按段匹配的行为。命令的输出和存储职责由各自的入口决定。

~~~mermaid
flowchart LR
    D[DataCite 首页] --> R[DataCiteRecord]
    Z[Zenodo 分页批次] --> T[六字段 Dataset]
    R --> F[按各段标题和描述匹配]
    T --> F
    F -->|DataCite 候选与命中原因| P[控制台预览]
    F -->|Zenodo 命中记录| S[DatasetStore 锁内合并]
    S --> N[新增报告]
~~~

1. `Main` 取得一次 `clock.instant()` 并创建 `ScanWindow`。`DataCiteScanCommand` 先通过 `KeywordConfig` 载入本轮配置。词表无效会在访问网络之前结束。
2. `DataCiteClient.fetchFirstPage` 用 `KeywordQuery` 生成带 OR 的短语组和 `created` 闭区间。客户端明确指定 `query`、`resource-type-id=dataset`、`sort=-created`、`page[size]=25` 和 `page[number]=1`。`MetadataHttpClient` 检查状态并限时收齐正文。首页方法的调用签名只接受词表与窗口。
3. `DataCiteResponseParser` 读顶层 `data` 和 `meta.total`，核对页容量、返回的页号和首页计数。`links.next` 只产生“是否提供链接”的信号。JSON:API 错误文档、截断或结构错误使整次预览失败。单个坏资源带原数组序号列入跳过清单，其他有效资源继续展示。
4. 解析器为每个有效资源构造一个 `DataCiteRecord`。命令把各段标题、描述传入 `DatasetFilter.matchingKeywords`，展示命中和未命中的有效候选。字段缺失与可能属于 Zenodo 的条数都以本页有效记录为分母。平台总数来自 `meta.total`。[客户端](../src/main/java/researchradar/DataCiteClient.java) · [解析器](../src/main/java/researchradar/DataCiteResponseParser.java) · [报告](../src/main/java/researchradar/DataCiteScanCommand.java)

| DataCite 输入 | 映射与校验 |
| --- | --- |
| `data[].type` 和 `attributes.types.resourceTypeGeneral` | 前者取 `dois`，后者逐条核对为 `Dataset` |
| `id`、`attributes.doi` | 顶层 ID 应有 DOI 的前缀和后缀。双份 DOI 仅折叠 ASCII A–Z 核对，报告保留 `attributes.doi` 的拼写。该属性缺失时使用资源 ID |
| `attributes.titles[].title`、`attributes.descriptions[].description` | 每段非空白文本单独保留，标题至少一项。描述缺失对应空列表，错误的数组或元素类型产生逐条诊断 |
| `attributes.created` | 解析带时区偏移的时间并核对闭区间。`registered` 记录另一项操作，`published` 和 `publicationYear` 表达出版信息 |
| `attributes.dates[]`、`published`、`publicationYear` | 取首个非空 `dateType=Issued` 的 `date`，然后依次尝试后两项。报告标明所用字段名，三处均缺失时显示“未提供” |
| `relationships.client.data.id`、`attributes.url` | 前者是仓储账户，后者是仓储填写的 HTTP(S) 页面。两项都可以缺失。仓储线索优先采信账户，缺账户时只检查页面主机是否为 `zenodo.org` 或 `www.zenodo.org` |

两套解析结果都有有效项和逐条诊断。Zenodo 的计数还可能只提供下界，DataCite 本版要求 `meta.total` 为非负整数。Zenodo 的有效项可以进入六字段存储，DataCite 的多值文本和可变精度日期由预览模型承载。V0.1.4 报告记录了引入统一模型前的接口草案。[字段对照与接口建议](reports/V0.1.4.md)

## Zenodo 扫描的执行顺序

1. `Main` 识别 `--scan-zenodo`，绑定默认历史路径，以一次 `clock.instant()` 构造 `ScanWindow`。该对象固定截止时刻并计算七天前的起点，请求、验收每条记录和报告都使用同一对边界。
2. `ZenodoScanCommand` 先加载 `KeywordConfig`。配置快照给出来源和本次的 `DatasetFilter`。批次用筛选器的有序词表和窗口生成一个查询字符串，从页号 1 开始，每轮只调用一次 `ZenodoClient.fetchRecent(query, number)`。完整正文超时会取消等待，中断会恢复线程标志。非 2xx 在进入解析器前抛出异常。
3. `ZenodoDatasetParser` 读取整份文档，验证 `hits.hits`、`hits.total` 和 `links.next`。对单条候选先核对平台字段和类型，再构造 `Dataset`。描述缺失时仍检查页面链接等必填项。批次按页累积有效记录、跳过原因和原始候选身份。任何页失败都会带页号抛出异常，此时尚未打开历史。
4. `DatasetFilter.findMatches` 把每条有效记录与全部词比较。标题或描述命中任一词，就产生一个 `Match`，其中保留原对象及按词表顺序排列的全部命中词。结果保留输入顺序和跨页重现，供存储层逐项判重。
5. `DatasetStore.mergeAndSave` 在原有锁的保护下加载历史，逐条调用 `DatasetCatalog.add`。只有首次加入的对象才进入本批新增清单。完整目录写入临时文件，关闭字符流后原子替换历史。返回的 `SaveResult` 提供新增清单、重复数和总数，`added()` 取清单长度。
6. 保存成功后，批次和命令分别从有效记录和筛选命中计算缺描述条数。命令从同一个 `SaveResult` 打印新增数和新增详情，详情共享 `Main.formatDataset` 的“未提供”提示。每项新增的命中原因由已保存的首次内容决定。逐词统计来自本批全部有效命中，包含历史中已存的记录。配置、传输、整页解析或保存抛出 `IOException` 时，入口得到退出码 1，原因进入标准错误。

## 类的职责

| 类 | 管理的内容 | 主要协作方 |
| --- | --- | --- |
| `Main` | 参数分派、模拟目录、本地命令、共享六字段显示格式 | 用户、扫描命令及存储 |
| `KeywordConfig` | 选择工作目录文件或类路径资源，严格解码 UTF-8，保存实际来源和筛选条件 | 扫描命令、DatasetFilter |
| `ZenodoScanCommand` | 采集完成后筛选、保存一次，从同一个保存结果输出新增详情 | 分页批次、筛选器和存储 |
| `ZenodoScanBatch` | 请求预算、是否继续翻页、按页累积、重复页识别和候选覆盖统计 | 客户端、解析器及扫描命令 |
| `ScanWindow`、`KeywordQuery` | 精确到毫秒的 UTC 闭区间、检索短语转义与 OR 表达式 | 两个来源的请求与时间校验 |
| `MetadataHttpClient` | 单个参数值的 UTF-8 编码、匿名 GET、完整响应时限、恢复中断标志与状态检查 | 两个平台客户端 |
| `ZenodoClient` | Records 地址、原文命令和逐页查询的 Zenodo 参数 | 原文命令及扫描命令 |
| `ZenodoDatasetParser` | 平台字段、类型与日期校验，单条错误和整页错误 | Jackson 和 Dataset |
| `DataCiteClient`、`DataCiteScanCommand` | DOI 首页查询与只读报告 | 传输层、配置、解析器和筛选器 |
| `DataCiteResponseParser`、`DataCiteRecord` | JSON:API 映射、日期出处、仓储线索和只读多值字段 | Jackson 和 DataCite 命令 |
| `Dataset` | 不可变的六字段及构造约束 | 解析器、模拟目录和历史读取 |
| `DatasetFilter` | 关键词首次拼写、顺序与大小写比较，筛选记录及各自命中原因 | 本地模拟筛选和真实扫描 |
| `DatasetCatalog` | 来源与 ID 的精确身份、首次内容、插入顺序和快照 | 模拟目录及存储 |
| `DatasetStore` | 历史路径、JVM 共享保存许可、文件锁和安全替换 | 目录与调用命令 |

批次的构造方法为私有，调用方通过 `collect` 取得可处理的结果。发生错误时，调用者只收到异常。局部变量引用的部分批次随后可以由 JVM 回收。客户端与存储通过构造方法传给扫描命令。生产入口使用公开 HTTPS 和本机历史，测试用同一组类连接回环地址和临时文件。把传输、平台格式和持久化放在各自的类中，允许平台更换字段路径时只调整解析器及其测试。

## 配置文本怎样进入一次请求

文件读取只发生在扫描启动时。`Files.notExists(path, NOFOLLOW_LINKS)` 为真才读取类路径资源，已设置的悬空文件链接、目录、读权限错误、无效 UTF-8 或空词表都会产生配置诊断。默认资源名 `researchradar/keywords.txt` 同时适用于开发类目录和 JAR。词表用 `LinkedHashMap` 将小写比较键对应到首次拼写，`putIfAbsent` 同时保留原顺序。

例如两行 `code review` 和 `CI "log"` 对应下面的查询骨架。第一个括号让同一范围约束每一个选项。

~~~text
("code review" OR "CI \"log\"") AND created:[起点 TO 终点]
~~~

`KeywordQuery.quotePhrase` 先转义反斜杠再转义双引号，确保每行在检索语法中是一个短语。两个客户端在构造 URI 时都调用 `MetadataHttpClient.encodeParameter`，将查询整体按 UTF-8 编码一次。短语中的 `&` 成为 `%26`，参数之间的 `&` 仍起分隔作用。Zenodo 参数名为 `q`，DataCite 为 `query`。[查询表达式](../src/main/java/researchradar/KeywordQuery.java) · [HTTP 传输](../src/main/java/researchradar/MetadataHttpClient.java)

## Zenodo 分页如何终止

`ZenodoScanBatch` 的本地页号只会加一，共享的 `Pagination` 在第 10 页后关闭继续请求的入口。`PageNumbers` 先把 `links.next` 的原始查询串按参数分开，再分别解码，要求有且只有一个正整数 `page`。批次核对它恰好等于当前页号加一。即使该链接更换主机或附上另一组查询，实际请求仍采用客户端原端点、原 OR 表达式、排序与窗口。HTTP 重定向交给失败处理。

| 当前页和已有证据 | 决策 |
| --- | --- |
| 非空，链接给出连续下一页号，或候选总数／下界大于累计实收 | 继续。缺少链接也能从固定端点取得下一页 |
| 非空且正好 25 条，无链接，可用的精确总数已经取足 | 自然结束。若总数未知，花一次剩余预算探测 |
| 少于 25 条，无后续信号 | 自然结束。空数组同样可以成为自然末页 |
| 第 10 页仍需翻页或探测 | 返回已取得的批次，标为有限覆盖。若第 10 页已自然结束，报告只注明到达数值上限 |
| 页号回退、跳号、重复参数、整页重放、空页与后续指示矛盾 | 抛出含页号的错误，命令在保存前退出 |

`PageMembers` 将每页所有可辨认 ID 排序后保留为只读列表，重复次数也参加比较。缺 ID 的元素用另一份排序列表保存其 JSON 文本。两份列表相等就认作整页重放，能识别多页轮回和 ID 相同但顺序或标题发生变化的整页。这个检测用的排序副本与送往业务层的列表分开。只有部分成员重叠时，两页均进入正常流程。

## 如何核对 Zenodo 报告中的数量

**平台候选覆盖。** 每个原始元素都进入实收条数。计算分子时，`HashSet` 对所有可辨认的候选 ID 去重，连标题不命中或缺描述的记录也包括在内。分母使用各页相容的精确 `hits.total`。实测为非负整数，解析器也能识别 `{value, relation}` 中的 `eq` 或 `gte`。只有下界、总数冲突、已见不同 ID 超过分母或存在无法辨认的 ID 时，报告注明覆盖比例无法核实。精确分母为零时显示“不适用”。

**本地命中和逐词计数。** 一次有效输入带有三个命中词时，筛选命中数增加一。每词各有一个 `Set<String>` 收集与之匹配的 Zenodo ID，整批另用一个集合统计不同的命中 ID。若下一页再次出现相同 ID，同一词的集合大小保持原值。若后一次的标题含有新的词，该 ID 可以进入那个词的集合。零命中的词也有一行报告。每词可交叉，逐词数相加得到的是“词与 ID”的配对数。

**字段完整性。** `原始数 = 有效数 + 跳过数`。在有效列表上统计 `!dataset.hasDescription()`，得到进入筛选的缺描述条数。在命中列表上使用同一条件，得到其中凭标题入选的条数。两数之差是因标题未命中而排除的缺描述记录数。同一身份出现两次会分别参与这两项统计。已因其他字段错误跳过的候选只进入跳过数。

**本地新增。** 每次命中都送入同一个 `DatasetStore.mergeAndSave` 调用。来源与 ID 的联合身份同时处理原有历史与本批早先出现的命中。因此 `有效数 = 筛选命中数 + 排除数`，`筛选命中数 = 新增数 + 重复数`。新增详情的关键词取决于首次保存的内容，六字段模型和历史格式继续通用。

## 从一条 Zenodo 命中到一个 Dataset

路径相对于 `hits.hits` 的一个元素。三个字符串字段的原文保留规则同样适用于引号、Unicode、换行及 HTML 标签。

| 输入路径或常量 | 处理规则 | 去向 |
| --- | --- | --- |
| `id` | JSON 正整数按十进制无损转换，非空白字符串按原文保留。拒绝小数与其他类型 | `Dataset.id` |
| `metadata.title` | 必填非空白字符串 | `Dataset.title` |
| `metadata.description` | 缺键或 JSON `null` 传入空引用。字符串传原文，其他类型逐条报错。构造时将空引用、空串、纯空白统一为 `""` | `Dataset.description` |
| 固定来源 `Zenodo` | 所有通过该解析器的记录共用 | `Dataset.source` |
| `metadata.publication_date` | `LocalDate.parse` 要求有效、完整的 ISO 日历日期。年、年月和假闰日会跳过 | `Dataset.publicationDate` |
| `links.self_html` | 必填，须为带主机的绝对 HTTP(S) URI。保留响应中明确给出的页面地址 | `Dataset.link` |
| `metadata.resource_type.type` | 必填字符串且等于 `dataset` | 类型校验 |
| 顶层 `created` | 必须是带偏移的 ISO 日期时间，换算到 UTC 后核对闭区间 | 近期候选校验，不写入历史 |

字符串 `"002"` 保留前导零，数字 `101` 与字符串 `"101"` 都映射为身份中的 `101`。`links.self` 可以是 API 地址，缺少 `self_html` 或发布日期会产生对应的诊断。两条来源与 ID 一致而内容不同的记录只保留首次内容。

**记录级错误。** 元素或资源类型错误、必填字段缺失、描述类型错误、日期或地址无效、创建时间越界时，跳过这一条。页号和数组序号都从 1 开始，每条记录报告第一个未满足的条件。保留其余合格项继续筛选。

**整页错误。** JSON 截断、尾随内容、重复键、缺少合法数组，分页字段无效或服务端超出每页 25 条上限时，整次扫描失败。解析完成之前不会创建历史目录或打开锁文件。无后续信号的空数组会结束分页，首次成功保存空批次时文件包含 `count=0`。

## 存储的并发边界

`DatasetCatalog` 用 `LinkedHashMap` 保存首次对象，私有身份类型逐字段比较来源和 ID。`DatasetStore` 在 JVM 内先以 `tryAcquire` 领取唯一保存许可，再打开同目录的固定锁文件并取得操作系统锁。整个“读历史、合并、写临时文件、替换”处于同一临界区。失败的竞争者在打开通道前返回，独立 JVM 仍受文件锁约束。只读操作可在原子替换前后读取一个完整快照。

历史仍使用 UTF-8 Properties 的 `count` 和六个有编号的字段。有效或悬空的最终路径符号链接均不能作为保存目标。读取与编码失败、历史损坏、锁冲突和替换失败都会返回错误。此机制面向遵守同一保存协议的写入者，要求本机文件系统支持同目录原子替换。每次成功的 Zenodo 扫描都完整读写历史，包括零命中和全重复的批次。

`DatasetStore.required` 先检查属性名是否存在，再把值传给构造方法。外部 JSON 允许来源省略描述，Research Radar 写出的快照要求六个属性名齐全。`dataset.0.description=` 的值可以合法读回为空串，删掉这一行会使整个快照读取失败。V0.1.3 可直接读取 V0.1.2 的合法文件，原有记录先于新增项进入目录。[六键兼容性测试](../src/test/java/researchradar/store/DatasetDescriptionStoreTest.java)

## 其他五种入口

无参数及单关键词从三条模拟数据开始。`--save-demo` 把模拟记录交给同一存储，`--list-saved` 恢复已保存的全部来源。`--fetch-zenodo` 沿用原有短语、类型和页大小，成功时原样输出正文。Zenodo 扫描和模拟保存在同一工作目录中共用历史，来源不同的同 ID 仍各自独立。

Zenodo 每页容量来自 Records 文档，创建时间字段与降序映射分别见搜索指南和项目配置。[Zenodo 搜索指南](https://help.zenodo.org/guides/search/) · [Records API](https://developers.zenodo.org/#records) · [排序配置](https://github.com/zenodo/zenodo-rdm/blob/master/invenio.cfg#L546-L549) · [V0.1.3 线上证据](reports/V0.1.3.md)
