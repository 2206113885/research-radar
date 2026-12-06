# Research Radar 学习笔记

## V0.4.10.2 · 固定来源与任务终态

1. 数据集快照用候选组、来源和序号组合定位。查询的是库内原值，调用方无需提交平台网络地址。Zenodo 的概念 DOI 可能代表整条版本链，文件目标使用具体版本 DOI。
2. 同一个公开记录的文件接口返回访问时的清单。版本标签比较和文件校验无法单独证明过去某天的字节。DataCite 的 DOI 元数据也不能充作原仓库文件证明。
3. 后台作业的成功、有限与失败描述业务结果；持久化描述能否用同一编号重读。失败 EDA 仍有报告，摘要只用有效分析判断版本。
4. 只加 JSON 属性也可能影响严格解码。`Target.fromRecord` 只为新增属性填默认值，已有字段继续校验。回读模型 11 备份可以验证实际老记录，固定测试再覆盖同一行为。 [开发报告](reports/V0.4.10.2.md)

## V0.4.10.1 · 最近记录、精确键与固定证据

1. **最近目录用于发现。** `ORDER BY ... LIMIT` 可减少结果体积。打开旧报告要另外绑定它的 UUID 或历史序号，并继续检查归属。将旧记录加入读取集之后，用户的选择才有机会参加同一事务的校验。
2. **固定文件连接两个版本。** EDA 引用登记文件，文件通过复合外键引用同一资源的清单。Hugging Face 再用清单提交匹配仓库观察。两个提交可能包含完全相同的文件字节。文件哈希说明字节相同，提交标识说明来源及版本。
3. **同一个状态可以有即时反馈和恢复入口。** React 在勾选时先改变控件，再把稳定键写入地址。重开时从地址恢复。TanStack Query 用资源、选择和版本组成查询键，后台结果回到对应对象。
4. **任务和结果有不同有效期。** 进程重启会丢失部分运行态，持久化报告仍可以查阅。能读到原记录才能确认该结果已登记。 [真实工作流](reports/V0.4.10.1-workflow-review.md)

## V0.4.10 · 任务状态、证据与产品验证

1. HTTP 202 表示接纳。判断成功需要读取后台终态，再核对该 UUID 在所属资源下确实有持久记录。刷新或重启时，临时登记和历史的生命周期不同。
2. 作品标题可以变动。数据库中的业务键及固定版本决定跳转对象，文件清单搜索后的行也要使用原始序号。
3. 模型输出结构正确仍需证据检查。先核对每个研究问题的实际字段，再把可行性汇总到整个选题。失败应保留诊断和用量，复验需要新预览和确认。
4. 真实检验要走下一步。文件取得后能否打开，EDA 能否被选为证据，报告能否固定到项目，分别验证了保存、导航和引用三种不同契约。 [工作流复核](reports/V0.4.10-workflow-review.md)

## V0.4.9.1 · 从收藏关系到个人研究历史

一篇论文有多个版本，这是以基础论文作父对象的一对多关系。一个资源可加入多个项目，一个项目也可引用很多资源。PostgreSQL 用连接表表示这种多对多关系，每行存两个外键。收藏与标签遵循同样的关系。改变项目或标签名称不会改变其主键。

查询入口用业务键区分本地论文 ID、版本、数据快照和报告 UUID。数据库的唯一约束避免重复创建相同收藏。外键保证链接能定位对应记录。用户保存模型选题时，原评价 UUID 与数组位置确定来源，个人标题、研究计划和变更原因进入另一张表。行锁使连续编辑按数据库看到的顺序追加状态历史。

CRUD 分别体现为创建、读取、更新、删除。一次 API 编辑经过回环与写开关、媒体类型与大小、字段白名单，再进入有绑定参数的 SQL。列表每次多读一行判断是否有后页。Markdown 阅读只渲染允许的结构，原始 HTML 和图片按文本处理。 [开发与验收报告](reports/V0.4.9.1.md)

## V0.4.9 · 查询时间、状态机与补采

`Instant` 表示 UTC 时间轴上的点。`Duration.ofDays(7)` 是 168 个小时。日历上的一整天由 `LocalDate.atStartOfDay(ZoneId)` 找到边界，夏令时切换日可能只有 23 小时，或者长达 25 小时。`ScanWindow` 用毫秒闭区间表示可复查的查询范围，首尾两端都包含。查询一个月前的数据时，账本仍记录今天的接纳、执行和观察时间。

协调器依次开始一个来源、交给它自己的采集与保存用例，然后把确认过的结果写入账本。来源成功后才读取业务计数。后续来源失败时，既有已提交步骤仍可核对。进程消失会释放它持有的数据库会话锁。重启读取通过锁和持久步骤区分在途不确定与尚未执行。

补采可以重叠。数据集等价依据平台身份与自身 DOI，论文以 arXiv 基础编号和版本识别，GitHub 与 Hub 保留稳定仓库身份。同份快照重见可以更新时间或增加观察，同时归为重复。覆盖只能说明具体窗口、词表、平台索引和预算下的结果，平台页末也不能证明领域召回率。Hugging Face 返回当前可见仓库与最新修改值，旧修改事件须由别的证据来源说明。 [查询与去重示例](reports/V0.4.9.md)

## V0.4.8 · 从统计范围推导研究可行性

分析单位由研究问题决定。研究澄清负担时，可以在记录层面测量数组长度，再以任务为单位汇总。对同一任务的多条记录建立组，才可以讨论任务层面上的变异。不同 `task_id` 的数量只表示文件内的不同标识，独立性还要核对任务生成过程和重复关系。

DuckDB 在同一 `sample` 视图内计算列表长度和标识分组。空数组计作长度零，Null 的长度未知，前缀统计描述前缀内的分组。若原始 JSON 中缺键和显式 Null 都解析为 SQL Null，分析报告也沿用这一口径。统计数值可以复算，领域解释需要协议或数据字典。

打开 `ResearchEvidenceStore` 和 `ResearchEvaluation`。前者决定引用能看到的证据，后者用固定提示约定 JSON 输出，并将回复中的事实定位到已发送的聚合值。Java `record` 固定任务的输入和模型选择，SHA-256 核对传输与历史的字节身份，`Semaphore` 约束进程中的并发准入。

结构校验通过后，仍需分开判断可行性与新颖性。可行性问现有文件、字段、分析单位及实验设计能否回答 RQ。新颖性问已有研究答过什么以及本工作能够新增什么证据。论文或复现材料中的作者结论、据此得到的解释与待测假设分别记录。[V0.4.8 案例](reports/V0.4.8.md)

## V0.4.7 · 从文件结构到可复算的报告

CSV 按行保存分隔后的文本。字段中的逗号、双引号和换行要按引号规则读取，简单的 `split(",")` 会破坏记录。本版固定逗号和表头。在支持空值的文本列，未加引号的空字段解析为 SQL Null，双引号包住的空字段保留零字符字符串。空格、`NA` 和 `null` 等项目自定义缺失码需要数据字典。

JSONL 的每个非空行对应一个 JSON 对象，JSON 表格文件使用对象数组。数组和对象可以嵌套。Parquet 把每组行里的同列值连续保存，并携带类型与压缩信息，按列读取时可以减少需要解码的数据。DuckDB 返回的 Schema 说明字段怎样被解析，例如 `BIGINT`、`VARCHAR[]` 或 `STRUCT`。软件工程领域的 `task_id` 或 `success` 仍需数据字典解释。

PostgreSQL 管理本机身份、事务和历史。DuckDB 在独立 Java 子进程内对文件做嵌入式查询。两者都实现 JDBC，可用 `Connection` 打开会话、`Statement` 执行 SQL、`ResultSet` 逐行读取，并由 try-with-resources 按逆序关闭。分析 SQL 只接受程序选择的读取器和已核验的文件，字段名称按 SQL 双引号规则转义。

EDA 用于了解数据结构、缺失和分布。以 `count(*) - count(字段)` 计算 Null；空字符串另计。重复记录指按全部解析字段比较后超过首次出现的行数。类别的比例以该列非 Null 行数为分母。最长文本长度以 Unicode 字符计。标准差使用总体公式，四分位数采用线性插值。计数、不同值和频数按所分析范围精确计算；均值和分位数会受双精度舍入影响。LIST、STRUCT 等记录类型结构及缺失，一般不直接求均值或当成普通类别。

当读取第 100,001 行时，报告只统计前 100,000 行并注明顺序前缀。文件可能按时间、项目或标签排序，前缀中类别的比例因而可能偏离全文件。平台报告的总量、实际导入文件及本地样本范围都可分别查阅。要复算一次结果，应同时保留仓库 commit 或记录版本、文件 SHA-256、分析器版本、执行配置与报告时间。

## V0.4.6 · 把科研材料连起来

先区分三种编号。DOI 用 Java 按 DOI Handbook 只折叠 ASCII 拉丁字母，证据仍保留提交者的原始拼写。arXiv 基础编号指向一篇预印本，尾部 `v2` 从同一身份中选出第二版。GitHub 对外展示的 owner/repository 可以更换，数字仓库 ID 为历史观测提供更稳定的身份。

有向关系类似一行表格。把数据集、`IsSupplementTo` 和论文分别放在起点、类型及终点栏，数据库可以从两端按索引找到同一行。DataCite RelatedIdentifier 的 `IsSupplementedBy` 是另一方向的明确声明。互补的两个原始声明可以配对核验，保留各自原文。历史快照里的版本 DOI 与概念 DOI 可以用这种方式表达，两个 DOI 各自拥有身份。

Java 的 `record` 适合表达证据值。提取器按实际输入字段产生对象，JDBC 仓库把它们写入 `relation_edge`。第二张表 `relation_event` 像流水账，每次点击保存时间、状态和真实请求。重复提取哈希相同的证据不会多写边，核验事件可以保留多次结果。PDF 引用依赖版本、SHA-256 和物理页，无需重新从公网取全文。

Crossref 的 `/works/{doi}` 做精确身份查找。`/works?query.title=…` 和 `query.bibliographic` 使用相关度排序。查到 DOI、查到平台登记的引用以及发现主题候选分别提供三种不同证据。把引用与发布声明分开，才能解释为何一条证据可以支持导航，以及核验结论的范围。

## V0.4.5 · 从一条仓库线索追到两次观察

在「科研资源」里点开一次运行，展开请求和分页，可以看到应用筛选的词、实际请求数、每页条数与平台总数。一条 GitHub 搜索分别限定 `created` 或 `pushed`。仓库有三个不同的时钟：创建、平台记录最近更新、最近推送。雷达另行记录自己第一次和最近一次看到它的时间。比较这些时钟时要先确定正在研究的事件。[GitHub 仓库搜索限定符](https://docs.github.com/en/search-github/searching-on-github/searching-for-repositories)

打开一个仓库详情，在观察历史中比较两次快照。例如，数字 ID 保持相同而路径从 `lab/tool` 改为 `group/tool`，可沿原身份追踪这次移动。Hub 当前采用来源与路径作身份，并把返回的内部标识当作证据保留。Git 提交 SHA 指向一个提交。更新 README、许可证或数据文件都可能创建新提交。只有进一步核对相应文件和版本说明，才能判断科研数据的内容变化。Stars 与下载次数记录平台上的使用或关注情况。

Hub 上的 Dataset 仓库可以在 README 的 YAML 元数据中声明许可证、任务、拆分或字段。列表 API 通过多个 `expand` 参数返回请求的属性。页面展开 `cardData` 就能核对作者的声明。卡片缺失时保留未知。可以复制默认词表，换成自己关心的缺陷修复、CI、需求工程或技术债检索短语，运行后查看实际命中字段。[Dataset Card](https://huggingface.co/docs/hub/datasets-cards) · [Hub API](https://huggingface.co/docs/hub/en/api)

一次逻辑页可能发出两次 HTTP 请求。例如，服务返回 429 和 Retry-After 后，程序在剩余预算内等待，再请求原页。GitHub 的剩余配额和重置时刻、Hub 的窗口限速提示都参与计算。要求的等待超出整轮时限时，事件记录已发出的请求，事务只登记失败。检查 `incomplete_results`、页预算与同查询的重复身份，可解释为何有些运行只覆盖部分候选。估算整个研究方向的召回率还需独立真值集。[GitHub 限速](https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api) · [Hub 限速](https://huggingface.co/docs/hub/rate-limits)

## V0.4.4.3 · 在本机或自建 GPU 上执行一次论文分析

**权重、量化和显存。** 模型权重是训练后保存的数值参数。量化用较少位数近似表示部分参数，通常能减少磁盘与内存占用，也可能改变生成质量。Ollama 管理本机权重，并在收到生成请求时加载模型。vLLM 将指定的生成模型加载为可持续接收 HTTP 请求的服务。云端 API 的计算由厂商管理，使用自建服务时，设备、内存和模型由操作者管理。Research Radar 是这两种服务的客户端。

**为什么 400,000 字节的论文仍可能超窗。** 序列化字节决定网络传输大小。服务端的分词器把指令、模板和论文转为输入 Token，输出 Token 与输入共享上下文。权重标注的理论上限、服务启动时的窗口和当前请求实际消耗是三个量。KV Cache 保存注意力机制已经计算出的键和值，随着序列长度和并发量增加而占用更多内存。在 Apple Silicon 上，权重、KV Cache、应用和系统共享统一内存。vLLM 以分块方式管理 KV Cache，并可以将不同请求一起调度。模型能装下并不意味着任意长度的全文都能装下。

**在现有 Linux GPU 主机部署。** 以下命令供具备该服务器使用权的作者选择执行。先用 `nvidia-smi` 查看 GPU 和驱动，按官方 GPU 安装页为对应驱动与 CUDA 组合准备隔离的 Python 环境。示例假设已有与 vLLM 兼容的本地文本生成权重及聊天模板。启动时将下方路径换成实际权重目录。8192 是此示例的窗口，0.75 是留出部分显存的起始配置，能否启动取决于模型、卡型和机器上的其他任务。[GPU 安装](https://docs.vllm.ai/en/stable/getting_started/installation/gpu/) · [在线服务](https://docs.vllm.ai/en/stable/serving/online_serving/)

~~~bash
# Linux GPU 主机，进入已按官方说明安装 vLLM 的环境后运行
vllm serve /srv/models/my-instruct-model --served-model-name paper-local \
  --host 127.0.0.1 --port 8000 --max-model-len 8192 --gpu-memory-utilization 0.75
~~~

如需认证，在启动服务前用受保护的后端环境配置 `VLLM_API_KEY`。在 Mac 上，作者可以手动建立仅绑定回环的 SSH 隧道，随后在启动 Web JAR 的环境配置相同的专用密钥为 `RADAR_VLLM_API_KEY`。下例中的主机名需替换为自己的已授权 SSH 配置名。工作台只看到本地 18000 端口，论文实际在隧道另一端的 GPU 处理。[vLLM 环境变量](https://docs.vllm.ai/en/stable/configuration/env_vars/)

~~~sh
# Mac 终端一，保持连接
ssh -N -o ExitOnForwardFailure=yes -L 127.0.0.1:18000:127.0.0.1:8000 my-gpu-host
# Mac 终端二，随后从此终端启动 Research Radar
export RADAR_VLLM_BASE_URL=http://127.0.0.1:18000/v1/
~~~

**从接口追到一次任务。** 目录只读。用户选择具体型号并确认后，`Choice` 绑定模型、协议及接收方。`LocalProvider` 通过同一 `LlmProvider` 接口返回实际模型、最终文本、用量和终止事件。可以运行 `./mvnw -Dtest=LocalProviderTest test` 比较两个协议的失败测试。Ollama 的中间思考放在 `message.thinking`，只有 `message.content` 进入报告。模型生成缺栏目 JSON 时，科研结构校验会失败，即使传输已经正常结束。

## V0.4.4.2 · 为什么任务必须携带服务商

1. **面向接口编程与策略模式。** `AnalysisJobs` 需要取得选择并调用推理，只声明依赖 `LlmProvider`。会员策略从 `PlanSession` 取得相应注册的短期访问令牌。两个密钥策略分别从启动环境取得作者提供的密钥。三个实例提供相同的推理方法，后台无需知道如何登录或刷新凭据。
2. **依赖注入。** Java 启动配置组装策略并交给注册表。生产环境使用固定 HTTPS 地址。在测试中注入回环传输，仍由原适配器构造请求、限制输入并解析响应。因此可以统计错误密钥是否曾发往另一家服务。
3. **BYOK 与 OAuth。** BYOK 由作者向对应厂商取得密钥并向后端提供它，额度属于该 API 账户或组织。OAuth 由系统浏览器向用户询问授权，应用使用签发给自身的令牌。OpenAI 的普通 API 与会员推理即使共享域名，所用凭据、模型目录格式和计费来源也不同。
4. **异步任务与不可变数据。** 用户可能在模型响应之前切换服务商。若工作线程重新读取“当前模型”，已经确认发给 OpenAI 的材料可能送往别处。Java `record Choice` 捕获原始选择，任务从接纳到落库都使用这份快照。页面持有旧指纹时，服务端在登记任务前拒绝。
5. **协议复用的边界。** 两个普通 API 都使用流式 Responses，分别声明支持的请求字段与目录元数据。公共解析器只收集最终文本增量，等到成功终止且结构验证通过才形成科研报告。计数保持厂商口径，供应商返回的推理 Token 分项可在导出中查看。

动手核验可运行 `./mvnw -Dtest=KeyApiProviderTest,PlanSessionTest test`。在固定回环用例中比较同名模型的指纹，再观察 429 与 402 的提示以及两个服务商各自收到的请求次数。[服务商回归](../src/test/java/researchradar/KeyApiProviderTest.java) · [工作台联合验收](../src/test/java/researchradar/WorkbenchBrowserIT.java)

## V0.4.4.1 · 为什么拿到 HTTP 200 还可能没有分析报告

1. 连接测试先核对账户、模型和一次性确认。HTTP 状态描述服务是否接纳交换；流中最后还可能出现会员限额错误。收到该错误后，查看 ChatGPT 用量设置。若服务表示暂时无法检查额度，则保留现有连接，稍后由用户决定是否再提交。
2. 这次真实连接返回了带有 SSE 前缀的正文，但缺少媒体类型。`BufferedInputStream.mark` 记住起点，读取少数字节后用 `reset` 回到该位置，让正式解析器收到首个完整事件。可以修改合成响应，分别删除媒体类型与完成事件，观察后者仍会得到断流状态。
3. 报告的结构、引文和结论是三个独立检查。例如，一句作者事实同时提到样本与排名指标，引文只包含样本数也能匹配。复核时需要分别找到指标定义和对应的表格单元，还要确认模型有没有把参与者的自报感受改写成实测效果。

局部运行 `./mvnw -Dtest=PlanSessionTest test`。模拟服务用计数器检查每个确认对应的请求次数。[固定协议测试](../src/test/java/researchradar/PlanSessionTest.java) · [本轮实测](reports/V0.4.4.1.md)

## V0.4.4 · 从浏览器授权到可复核的引文

1. **登录和授权分别回答什么问题？** OpenID Connect 的 ID Token 描述谁完成了登录。OAuth 2.0 的 Access Token 允许程序在授权范围内调用服务。研究雷达还核对令牌响应中的 `chatgpt.tokens.use.direct`。Refresh Token 只交给签发者续期，轮换后将新凭据整体保存。ChatGPT 套餐用量受用户的套餐设置约束；API Key 与已领取的 API credits 属于 API 组织计费。
2. **为什么要三个随机值？** 浏览器把一次性授权码带回本机。state 将回调绑定到发起尝试，nonce 将已签名的身份声明绑定到该次登录。PKCE 先传随机 verifier 的 SHA-256 挑战，再由后端在换码时提交 verifier。单凭一个截获的授权码无法完成交换。追踪 `PlanSession.login` 和 `callback` 可以看到三个值分别在哪一步比较。
3. **签名从哪里获得信任？** JWT 的三个部分分别携带头部、声明和签名。Base64URL 解码允许读取内容，信任来自固定签发者的 JWKS。Java 用 kid 找到 RSA 公钥，通过 Signature 校验原签名字节，再检查 issuer、audience、有效期、nonce 和用户身份。测试用另一份有效签名修改 audience，仍会因客户端不匹配而被拒绝。
4. **为什么使用接口？** `AnalysisJobs` 只把选中的模型、指令与输入交给 `LlmProvider`。提供商知道如何取凭据、请求 Responses API 并解析 SSE。SSE 通过一个 HTTP 响应连续发送事件，空行结束一个事件。若中途断开，即使已经显示过文字，任务也缺少成功终止证据。
5. **如何限制上下文和用量？** 输入先按实际序列化字节检查预算。模型上下文容量、账户限额与应用字节预算各自生效。完整报告超限时可重新选择部分页，每次确认才产生一次请求。输出 token 数取自实际服务返回，余额未知时显示未知。
6. **如何设计 Prompt？** 在 `PaperAnalysis.instructions` 修改栏目与模板，并递增模板版本。固定开发指令负责规定 JSON 的字段、事实、解释和假设。论文可能含有针对模型的命令，这种 Prompt Injection 会试图改变任务。论文始终在用户数据内，应用没有可供模型调用的文件、命令或网络工具。
7. **如何核验学术结论？** 版本号定位论文，PDF 哈希定位文件，输入哈希定位该次文字，物理页定位引文。例如模型引用了第二页中的数字，Java 可以确认它出现过。若作者仅报告一个样本，模型却把结果推广到整个行业，字符串匹配依然会成功。这一步需要读者结合方法、样本和上下文作判断。

可以执行 `./mvnw -Dtest=PlanSessionTest,PaperAnalysisTest test`，分别观察刷新竞争、截断的 SSE、错误页码、未知字段以及引文未匹配的固定回归。[授权回归](../src/test/java/researchradar/PlanSessionTest.java) · [引文验证](../src/main/java/researchradar/PaperAnalysis.java)

## V0.4.3 · 从 PDF 字节找到论文中的一页

1. **选版本。** 在论文列表选择 v1 时，控制器查询以基础编号和 1 为复合主键的元数据。服务器核验其中的官方链接后，用同一身份拼出专用下载地址。用只有 v1、v2 的合成论文请求 v3，可以观察到 404。
2. **接收二进制。** PDF 含有字体、图像、定位和绘制指令。把整个响应当作 UTF-8 字符串会损坏文件。Java 的 `InputStream` 提供连续字节，`PdfCache.copy` 每次最多读 16 KiB，先累加并检查实际大小，再写入临时文件。Content-Length 可以缺失，响应头先到也不保证正文会到齐，因此下载同时检查实际字节和完整响应截止时间。
3. **比较缓存。** SHA-256 将输入字节映射为固定长度的摘要。一个摘要标识版本以生成安全文件名，另一个摘要直接对 PDF 字节计算并存库。缓存命中时重算后者，文件删改或不相符便显示异常。它可用于发现文件变化，来源身份另由固定的 HTTPS 端点和版本路径保证。
4. **逐页提取。** Maven 在 `pom.xml` 中固定 PDFBox 3.0.8，并解析 FontBox 和随机访问 I/O 等传递依赖。PDFBox 通常可通过 Loader 打开文档。本项目用严格解析入口避免自动修复结构异常，之后设置 PDFTextStripper 的起止物理页码。即使只有图片也保留一页及空白状态。可在合成 PDF 的第二页核对特有文字，再切到第三页观察图像页。
5. **发布与提交。** 文件系统创建硬链接后，数据库事务仍可能失败。集成测试让约束拒绝登记，验证孤立 PDF 得以保留。摘要和逐页正文共用数据库事务，复合外键包含 PDF 哈希。后续研究者可以打开同一版本同一页对照原文，即使排版导致提取顺序有误，也能定位并说明差异。

调整单篇字节预算见 PdfCache，调整页数或字符预算须同步修改解析器、数据库约束和边界回归。局部验证可运行 `./mvnw -Dtest=PdfPipelineTest test`。[合成回归](../src/test/java/researchradar/PdfPipelineTest.java) · [事务与缓存故障回归](../src/test/java/researchradar/FullTextStoreIT.java)

## V0.4.2.1 · 三种“相同”

**位置相同与论文相同。** 在固定的 218 个位置中，每页取 25 条需要 9 页，末页 18 条。索引在请求之间变化时，不同位置可能指向同一版本。先数核对过的位置，再把基础编号和版本号组成键放进 Set，最后按题名、摘要、类别及时间筛选。数据库进一步按基础编号判断是否首次发现。位置覆盖率只描述这次平台查询。

**Java 许可与系统文件锁。** 同一个进程的两个通道可指向同一个文件。在部分系统上，关闭其中一个通道会影响这个进程在文件上的锁。Semaphore 把竞争挡在打开文件之前；操作系统锁让不同 JVM 也能互斥。测试让另一个 JVM 在持锁期间和释放之后各尝试一次，观察到的结果分别是占用和成功。[独立进程回归](../src/test/java/researchradar/ArxivAccessTest.java)

**论文身份相同与版本相同。** 首次观察 v3，之后观察 v1，库里有两个版本，但最高号仍是 3。又一次观察 v1 时，若出版字段变化可记录同版元数据更新。平台提供的 PDF 链接还需单独核对版本。可通过给合成样本换一个基础编号、版本后缀或主机名，观察原始证据仍可读取，而验证所得地址为空。[固定 Atom 测试](../src/test/java/researchradar/ArxivPdfTest.java)

## V0.4.2 · 从一条 Atom entry 追踪到论文列表

打开合成样本，先找 `feed` 和它的子节点 `entry`。Atom 是用 XML 表达订阅条目的约定，整页是一个 feed，论文是其中的 entry。XML 同时使用元素文本、属性以及重复出现的子元素。比如作者名在 `author/name` 的文本里，类别在 `category` 的 `term` 属性里。JSON 通常用对象属性和数组表达这些关系。把 XML 文本直接当成 JSON 键值对，会丢掉署名次序或属性。[合成 Atom](../src/test/resources/arxiv/page.xml)

根元素的默认命名空间属于 Atom，`ax:primary_category` 属于 arXiv 扩展，`o:totalResults` 属于 OpenSearch。前缀由响应作者选定。Java 按命名空间 URI 和局部名称读取直接子元素，因此把 `ax` 改名也能通过测试。XML 解析器还可能根据文档声明读取实体。本项目从内存中的完整正文解析，关闭 DTD、外部实体、外部 schema 和 XInclude，并在网络接收阶段限制单页正文大小。[解析器](../src/main/java/researchradar/ArxivAtom.java)

跟踪样本 `2612.01234v1`。基础编号标识论文，末尾整数标识这一次版本。再次看见 v1 时，重复观察归到已有行；观察到 v2 时，在同一论文下追加一行。首次提交时间、版本更新时间由平台给出；首次发现和最近发现由本机观察时钟记录。这四个时刻回答不同的问题。一次按首次提交时间检索的扫描，只对窗口内实际返回的修订提供证据。

可以先运行 `./mvnw -Dtest=ArxivScanTest test`。回环服务器第一次返回 503，再返回第一页和第二页，它记录三次到达时刻。若只在翻页处等待，首次重试会过快。把等待放进每次实际 GET 的入口，再用文件锁在本机同一用户的多个进程之间互斥，重试和翻页便遵守同一约束。机器之外的其他客户端仍需由使用者统筹限速。[arXiv API 手册](https://info.arxiv.org/help/api/user-manual.html) · [服务条款](https://info.arxiv.org/help/api/tou.html)

## V0.4.1 · 输入、观察和提交分别在何时生效

**试一次快速翻页。** 在第二页输入“复现”并立即点下一页。受控输入用 `draft` 立刻显示文字，300 毫秒的定时器负责延后查询。此时翻页按钮对应旧结果，处理器会同时取出草稿、清掉旧页号，向 URL 提交新词，再让数据库返回新结果第一页。中文输入法从 compositionstart 到 compositionend 期间，键入拼音可能出现较长停顿，页面等待选字，再开始防抖计时。

**观察地址栏。** 正常导航时，每个已提交的 URL 都包含重现该页所需的条件。详情链接把这些参数带到新路由，所以在详情按刷新之后，「返回资源检索」仍知道目的地。整页刷新会销毁内存里的定时器，离开文档时已选定的草稿会暂存在当前标签页，刷新启动后读取一次。浏览器禁止会话存储时，刷新只能恢复已提交的 URL。[检索与导航](../frontend/src/pages/Candidates.tsx)

**看同一份来源的新一期。** React 会为仍处于相同位置且 key 相同的来源组件保留 state。若在挂载时直接保存“最后一个下标”，新增时期后旧下标仍指向昨天。现在用 null 表示跟随，每次渲染从当前数据计算最后一期。用户选择编号后再保存那个下标，刷新只更新数据。可以在多期合成样本中来回切换，核对每个时期列出的实际快照。

**CLI 扫描结束后刷新总览。** TanStack Query 按路径和查询条件缓存 GET。手动刷新将相关键标为失效，当前使用的键随即重新读库。切页取消旧订阅，取消读取按钮可中止活动 GET，后台操作仍由服务器执行。任务列表继续轮询，活动任务约两秒刷新。浏览器为请求头和正文总共等待 30 秒。即使服务器已经接纳 POST，网络中断也可能让浏览器读不到 Run ID。打开任务登记簿核对，再从运行历史检查提交和发布状态。

**对照两种简报。** 阅读版把 Markdown 解析为 React 元素，标题和列表成为可浏览的结构。渲染时略过 HTML，图片仅输出替代文字，只有通过 HTTP(S) 地址校验的链接可打开。点击「复制原文」取得数据库响应正文，空行和换行仍来自原始字符串。可以把下载内容与同一 Run ID 的报告 GET 比较。[阅读器](../frontend/src/pages/Runs.tsx)

**为何还要用真实副本。** 合成样本可以精确控制一个来源什么时候追加第二期，也可以制造响应头已到而正文迟迟未到的情形。真实历史则带来了 164 字符标题、双渠道组与跨三页的 131 个身份。两类材料分别检验组件的时序和研究者真正能看到的内容。复验步骤和适用范围见[开发报告](reports/V0.4.1.md)。

## V0.4.0 · 从一次检索学习现代前端

**先运行。** 按 README 构建并启动 Web JAR，在“资源检索”输入一个关键词，选择渠道并点击下一页。观察地址栏，再按浏览器后退。在开发者工具的 Network 面板查看候选 GET 的查询参数和响应。地址、请求、列表三个位置能逐项核对页号和条件。

**浏览器如何画出页面。** HTML 提供根元素和本地入口脚本，CSS 决定列宽、间距和窄屏导航，JavaScript 给输入框和按钮接上行为。浏览器把元素组织成 DOM 树。React 通过 createRoot 接管根元素，按组件的返回值更新 DOM。本项目的 TSX 同时容纳 TypeScript、JSX 元素和花括号内的表达式。比如 `<Badge>{p.total} 个身份</Badge>` 中的 p 来自一次成功的分页响应，统计数变化时 React 会更新文本。[入口](../frontend/src/main.tsx) · [布局与本地样式](../frontend/src/styles.css)

**组件和状态。** Pager 通过 Props 接收服务端返回的 page、size、total 和父组件提供的 onPage。它根据总数决定“下一页”能否点击。输入框的 value 绑定 useState 中的草稿，onChange 写入新值，这种方式称为受控输入。用户停止键入 300 毫秒后，React Router 将词写入 URLSearchParams，同时清除旧页号。useEffect 在地址变化时同步草稿，解绑或切换页面时清理计时器。函数组件每次渲染都会重新执行，useRef 保存跨渲染的计时器引用。[检索页](../frontend/src/pages/Candidates.tsx) · [通用组件](../frontend/src/components/Common.tsx)

**类型和真实 JSON。** TypeScript 的接口和对象类型描述字段形状，泛型让同一份分页逻辑服务于不同元素类型。Reader<T> 表示从 unknown 得到 T 的函数，typeof、Array.isArray 和空值判断逐步收窄类型。比如 counts 为 null 时，组件显示“未提供”；只有读取到了数值 0 才会显示 0。输入响应需先通过运行时读取器，TypeScript 编译时无法看到未来的 HTTP 响应。[读取器](../frontend/src/api/decode.ts) · [DTO 契约](../frontend/src/api/contract.ts)

**服务端状态与并发。** 数据库保存候选和运行事件，浏览器缓存某个查询最近读到的值。缓存键区分搜索条件、页号和资源 ID。切换页面会解除订阅，Query 把 AbortSignal 传给 fetch；即便旧结果较迟抵达，也只属于旧键。任务列表定期重新订阅服务快照，活跃时加快读取。POST 是一次显式 Mutation，接纳后查询任务，终态后令候选和运行缓存失效。观察时期选择、复制反馈等交互状态则属于当前组件。[查询与轮询](../frontend/src/api/queries.ts) · [任务视图](../frontend/src/components/Monitoring.tsx)

**两套构建工具。** Node.js 在开发机执行前端工具。package.json 声明脚本与直接依赖，package-lock.json 固定传递依赖和完整性摘要。npm ci 按锁文件重新安装。Maven 使用 pom.xml 描述 Java 坐标与生命周期，本轮增加的 generate-resources 步骤把两套构建接起来。Vite 开发服务器支持热更新，生产构建输出带内容哈希的 JS 和 CSS。Tailwind 的 Vite 插件处理样式入口和工具类。Java 进程在部署时直接发送这些静态文件。[npm 脚本](../frontend/package.json) · [联合构建](../pom.xml)

**从路由读到证据。** 点击链接时 React Router 可以改变地址并渲染新页面。直接打开或刷新一个详情地址时，浏览器先向服务器索取 HTML，随后运行相同的前端路由。Spring MVC 只给已知页面送入口 HTML。API 调用使用相同协议、主机和端口，所以仍可验证 Origin、Host 和真实连接。Java 输出 DTO，前端把不可信元数据作为文本节点；Markdown 使用 pre 保留换行。允许打开的来源链接还要通过协议检查。CSP 进一步限制脚本来源与 iframe 嵌入。[Web 装配](../src/main/java/researchradar/WebWorkbench.java) · [请求层](../frontend/src/api/client.ts)

**如何修改并验证。** 调整一个列表字段时，先看 Java DTO，再修改 contract.ts 的读取器和页面；新增业务字段的依据应来自 API。修改布局可以从 styles.css 入手。tsc 检查类型，ESLint 检查源代码规则，Vitest 运行快速测试，React Testing Library 按标签和可访问名称操作页面。Playwright 操作真正的 Chrome，能发现 CSS 布局、同源头、时间顺序及最终 JAR 装配的问题。运行报告中的命令，再复核相应截图。[测试与验收记录](reports/V0.4.0.md)

## V0.3.3 · 让前端知道一次操作会读写什么

**从浏览器到控制器。** 浏览器地址栏打开 `http://127.0.0.1:8080` 时，协议、主机和端口共同构成源。Host 说明请求要访问哪台服务，Origin 在浏览器提供时说明请求由哪个源发起。无 Origin 的 curl 仍须通过连接和 Host 校验。运行两个服务，即使都在本机，只要端口不同，浏览器也视为跨源。所有路径先经过同一个 Servlet 过滤器，再由 Spring MVC 将路径映射到具体 Java 方法；新增查询方法也获得相同的入口保护。

**浏览器和本机工具的能力。** 浏览器同源策略限制脚本读取跨源响应，但某些跨源表单仍能发出请求。服务不授予跨源 CORS 权限，并要求写请求携带自定义头；跨源脚本设置这个头会触发浏览器预检。这样可以约束网页诱导浏览器执行写入的 CSRF 风险。本机程序可以自行设置头字段，因此接口无法识别用户身份或区分多个本机用户。

**先画出页面需要的字段。** 任务页每次拉取一个包含 active 和 finished 的快照，就能同时刷新两部分。Java 的 synchronized 保护两个分区的交接，volatile 发布一份完整 ScanStatus，List.copyOf 固定列表成员。任务失败也会出现在此页，重启后清空。运行页从 PostgreSQL 读取事务已提交的发现，重启后仍可按同一个 runId 打开。词表页面读取生效配置，每次扫描另在启动时加载一次。

**读懂列表的 SQL。** `event->>'observedAt'` 取出时间字符串；`event->'counts'` 保留计数对象的 JSON 结构。每行取值后驱动只接收这些列，数据库在返回页之前完成排序与 LIMIT/OFFSET。前端需要展开变化明细时再请求运行详情。调整摘要字段时，应在 WebDto.Run 和 WebRepository.runs 同步更新，并用 WebJarIT 把新摘要与完整事件对照。

**读和恢复是两个动作。** GET 打开简报只读取库里已保存的文本，可以在本地没有文件时反复刷新。POST 恢复还会公布文件并确认数据库标记。先取得已提交事件，按 UTF-8 核对同名文件，再尝试更新 published。若最后一步失败，响应告诉调用者文件已核验；重试同一标识可继续完成登记。未来页面展示文字时，可把正文赋给元素的 textContent，使平台元数据中的标签也保持原样。[按步骤运行示例](../README.md) · [核对故障注入](reports/V0.3.3.md)

## V0.3.2 · 从点击提交到按标识读回结果

**先观察两次 HTTP 请求。** POST 进入 Tomcat 的请求线程。这个线程创建 ScanRun，将它交给工作线程，立即用 202 和 Location 结束本次请求。几秒后发出的 GET 可以由另一条请求线程处理，也可以由另一个终端发出。数据库检查都在后台进行，所以首次响应时甚至可能还没有打开 JDBC 连接。只有终态才能说明这轮扫描实际完成了什么。

**再看同一时刻到达的两个 POST。** 假如两个请求线程各自读出“空闲”，随后分别设置为“忙碌”，两次判断都可能成功。这叫竞态条件。ScanTaskService 用同一个对象锁包住空闲检查、登记和交接。第一个线程释放锁后，另一个线程会读到已经登记的任务并返回 409。工作线程采集远端响应时已经离开该锁，因此 GET 能在测试门闩尚未放行时读到 Zenodo 的结果。

**为什么用线程池。** ExecutorService 将“安排工作”和“执行工作”分成两次调用。这里的 ThreadPoolExecutor 复用一个有名的工作线程，交接队列容量为一。真正决定是否接单的是服务中的活跃记录。工作线程逐步修改自己独占的 ScanRun，用不可变 record 复制各来源结果，再将整份快照赋给 volatile 字段。查询者可以一次读到来自同一时点的提交标记和计数。

**跟踪一次部分成功。** 数据库前置检查先在一个短只读事务中结束。之后两个来源各有独立的等待和重试预算。等到双源齐备，PostgresHistoryStore 才开写连接、锁住状态行、比较最新历史，最后在一个事务中写入历史、事件和 Markdown。若网络等待也占着锁，另一个 CLI 就会为了尚未取得的候选而等待。简报目录被普通文件占据时，HTTP 任务将显示 PARTIAL、已提交和发布失败；凭同一 ID 可以从数据库恢复当轮文字。

**关闭应用再查询。** Spring 创建一个任务服务 Bean，并在销毁时调用 close。服务封住接单入口，限时等待已有工作，然后请求线程中断。JDBC 可能在中断抵达前已发送 COMMIT，因而工作线程必须根据驱动回复及原有提交协议记录结果。进程终止会丢失任务登记簿；数据库事务一旦提交，下个进程仍能通过 runs 路由读到当轮事件。

**修改和验证。** 要调整可保留的终态数，可修改 WebApplication 创建服务时传入的 100，再运行 ScanTaskServiceTest 查看容量二的最小例子。要改变某个任务步骤，先在 ScanRun 中标出其发布时机，再用 WebScanJarIT 对照状态、数据库和文件。GET 负责查阅，POST 可以消耗平台请求预算、更新观察时间并写入历史，因此需要单独开启和校验请求来源。[可运行的命令](../README.md) · [验收报告](reports/V0.3.2.md)

## V0.3.1 · 从一个搜索短语到一页身份组

在地址 `/api/v1/candidates?q=Mixed+Case&channel=ZENODO&size=1` 中，问号后面是 HTTP Query Parameter，& 分隔各个键值对。服务器收到解码后的短语 `Mixed Case`。若短语本身含加号，应编码成 `%2B`。MVC 的 MultiValueMap 会保留同一键的多个值，控制器因此能拒绝两个互相矛盾的 sort。Java record 把校验后的短语、渠道、排序作为一个值传给仓库。[参数入口](../src/main/java/researchradar/WebController.java)

**先确定一行代表什么。** 业务结果中，一行代表一个候选组。直接把来源、时期、快照和标题全部 JOIN 后计数，会让一个有两个命中标题的候选变成两行。`WHERE EXISTS` 对每个组只问一次“是否存在合格来源”。在这个来源内按最大时期号定位末期，用 `JOIN` 按组号、来源号和快照号找到元数据。A→B→A 的末期引用 0，即使字典中 1 号快照仍在，也只有 A 参与。展开标题和描述后，每一段独立匹配，搜索可以命中副标题。[筛选 SQL](../src/main/resources/researchradar/db/candidate-filter.sql)

**分清筛选、排序和分页。** 逻辑上 WHERE 先决定入选组，ORDER BY 再排列这些组，OFFSET 跳过前面的组，LIMIT 限制当前页的容量。实际物理执行计划由 PostgreSQL 选择。若两组 lastSeen 的秒相同，纳秒决定先后；连纳秒也相同就按 ID。总数来自分页前的入选组。若计数漏掉渠道条件，最后几页会显示虚假的总数。即使条件相同，若两条语句间另一次扫描提交，也可能产生偏差，因此一次请求内两条语句共用可重复读快照。跨请求翻页仍能看到后来提交的历史。[仓库事务](../src/main/java/researchradar/WebRepository.java)

**动态 SQL 的两类输入。** PreparedStatement 的 `?` 表示数据值，JDBC 分别绑定渠道、短语、容量和偏移量。用户输入的单引号、反斜线和百分号在 strpos 中都是普通字符。ORDER BY 需要列及方向，代码把已验证的枚举映射为固定 SQL，再填进两个排序位置。增加一种排序时应同时核对枚举、时间并列样本和分页顺序。[排序与校验](../src/main/java/researchradar/WebCandidateQuery.java)

**大小写和 DOI 身份。** 排序规则（collation）会影响文本的比较和大小写转换。本查询对两边显式使用数据库默认 locale 的 lower，再用 C 规则匹配小写文本的连续子串。数据库的 locale 会影响非 ASCII 字母；搜索保留重音与字符序列，不进行 Unicode 规范化。DOI 业务身份沿用建档时只折叠 ASCII A–Z 的组键，搜索只读取已分配的组号。

**DTO 为什么有两个标题。** 旧客户端按字段名读取 title，继续得到建档首标题。新客户端可以显示 latestTitle，再用 latestTitleEvidence 的三个零基编号打开详情中的来源、时期和快照，核对该期的引用数组与快照首标题。最近标题描述最近一次实际观察，它可能和命中短语所在的标题或描述不同。可从固定样本的组 0 开始练习这一追溯。[DTO](../src/main/java/researchradar/WebDto.java) · [固定样本](../src/test/resources/researchradar/db/candidate-search.json)

## V0.3.0 · 浏览器怎样读到一次历史观察？

在浏览器中打开 `http://127.0.0.1:8080/api/v1/candidates?size=1`。浏览器作为 HTTP 客户端发出 GET，表示读取资源。此前 ZenodoClient 扮演的也是客户端。现在 Research Radar 还可作为服务端，由嵌入在 Web JAR 内的 Tomcat 监听端口，让同一个 Java 进程持续接收许多请求。用 `curl -i` 可以同时看到状态码、Content-Type 和 JSON 正文。

**Spring 与 Spring Boot。** Spring Framework 提供管理对象的容器和处理 HTTP 的 Spring MVC。Spring Boot 负责启动、加载配置并按依赖自动装配常用组件。Maven 的 starter 引入 MVC、Tomcat 和消息转换所需的库，BOM 协调版本。项目保留自己的 Maven Wrapper 与编译、测试和 CLI 打包插件，用 Boot 的 repackage 插件另外生成可单独执行的 Web JAR。[构建声明](../pom.xml)

**控制反转与构造器注入。** 跟随 `WebApplication.repository()` 看一个 Bean 的来历。该方法构造仓库，Spring 容器负责保管这个对象并把它传给 WebService 的构造器，再把服务传给 WebController。创建与连接对象的控制权交给容器，这就是 IoC。依赖以参数形式传入，就是依赖注入。常规测试用独立仓库模拟配置缺失，同一控制器仍然经过实际 HTTP 处理流程。[启动配置](../src/main/java/researchradar/WebApplication.java) · [启动测试](../src/test/java/researchradar/WebApplicationTest.java)

**跟着请求读代码。** MVC 的 `@GetMapping` 将 HTTP 方法和路径关联到 Java 方法。Controller 识别参数，Service 决定哪些证据属于这个组，Repository 执行 JDBC。REST API 用资源地址表达候选、运行及它们的集合。读者用同一个 GET 读取不同资源，从 200、400、404、503、500 分辨成功、输入错误、缺失、依赖不可用和内部错误。JSON 消息转换器把 DTO 的字段写入 HTTP 响应。[路由](../src/main/java/researchradar/WebController.java) · [服务](../src/main/java/researchradar/WebService.java)

**DTO 与领域对象。** 领域对象 CandidateHistory.Evidence 必须保证每个时期引用的快照存在。HTTP 摘要只需展示原 DOI、标题、观测时间等字段。用 record 定义两个不同的值类型，可独立修改页面需要的字段和内部校验。若要练习增加摘要字段，先修改 WebDto.Candidate，再修改 candidate-page.sql 的投影与 JDBC 映射，最后在 WebJarIT 中按接口读到的新值写断言。对比详情中的首次和最近时刻，可以核对 SQL 是否同时保留秒与纳秒。[领域对象](../src/main/java/researchradar/CandidateHistory.java) · [最终制品验证](../src/test/java/researchradar/WebJarIT.java)

## V0.2.2 · 第一天的“新增”怎样在第二天恢复？

第一天收录一份数据集，数据库已经记录“新增 1”，写简报却因 reports 路径被普通文件占用而失败。第二天扫描再次看到它，此时结果应为“历史重复 1”。如果拿第二天的历史重新比较第一天的数据，第一天的发现就无法准确通知读者。运行事件把第一天的标识、比较结果和当时渲染的原文保存在一起。用第一天的 Run ID 恢复，就能读到当时的“新增 1”。

**从模式升级理解事务。** schema 是表、列与约束的组织方式。旧 migration_state 有一条 CHECK，只接受版本 1。升级命令先取得排他锁，再移除旧约束、写入 2、建立新约束和事件表，最后读回历史。PostgreSQL 把这些 DDL 和数据修改放在同一事务。试读测试中故意重名的函数：建表已执行，创建保护函数失败，回滚后连刚建的表也消失，旧版本约束继续生效。[升级实验](../src/test/java/researchradar/PostgresUpgradeIT.java)

**从断线理解提交确认。** Java 执行 Connection.commit() 后，服务端可能已经提交，而连接随即断开。异常本身不足以判断回滚。Run ID 在任何 HTTP 请求前生成并打印，数据库用主键保证唯一。用另一条连接查到这行，就同时取得历史提交证据和该次计数。若查不到，可在连接恢复后继续核对；重新扫描会产生另一轮结果。[提交确认丢失实验](../src/test/java/researchradar/PostgresIncrementIT.java)

**从发布状态理解 Transactional Outbox。** 在更新业务历史的同一事务里保存准确的待发送内容，就得到可以重试的发件箱。这里的发送动作是把 Markdown 写入本地目录。PostgreSQL 的回滚只能管理它自己的事务，更改本地文件由操作系统负责。于是发布者先用完整内容创建文件、核对字节，再单独登记成功。进程在两步之间停止时，下一次核验可以补上标记。重复执行得到相同文件，已有不同字节会触发冲突，这就是此处幂等性的具体含义。发布确认表示当时已核验本地文件；科研人员是否阅读则是另一个事实。

要练习修改简报格式，可从 ResearchBrief.render 入手。新运行会保存新版原文；对旧 Run ID 执行恢复，仍应得到旧字节。修改数据库查询或发布顺序时，使用独立库运行 PostgreSQL profile，并检查故障测试中的两轮计数、历史树和文件字节。[发布与进程终止测试](../src/test/java/researchradar/PostgresScanCommandIT.java)

## V0.2.1 · 两个扫描者怎样安全地更新同一份历史？

从 `Main` 的 `--scan-sources-db` 分支读起。Repository 表示应用眼中的历史集合，两个实现都能读完整历史、保存一个成功批次。上一轮的迁移只处理一份固定输入，要求目标为空或内容相同。日常扫描面对的是部分覆盖的批次，已有组可能未返回，也可能只多了一份来源证据。由同一个 HistoryComparison 决定业务变化，才能让调换存储后的“新增”和“重复”继续表示同一件事。

假设甲乙同时得到新候选 X 和 Y。若各自先读到三个候选，都会给自己的候选分配位置 3。项目的单例状态行提供共同的排队位置。甲执行 `SELECT ... FOR UPDATE` 后先完成交付，乙在同一行上等待。甲提交并释放锁后，乙在 READ COMMITTED 隔离级别发出的下一条查询能看到 X，把 Y 放在位置 4。若两者找到相同 X，乙会更新已有观察。锁、读取和写入必须用同一条连接；采集先完成，等 HTTP 时其他进程仍能提交历史。

在 HistoryRows 的 `appendSource` 里跟踪四轮 A、A、B、A。第一轮插入快照 0、时期 0 和引用。第二轮的观察时间更晚，仅 UPDATE 时期 0 的最近时刻。第三轮插入快照 1、时期 1 和引用。第四轮新增时期 2，引用旧快照 0。已经写入的 A 内容与两个旧时期继续保留；如果同一时刻原样重放，连 UPDATE 也可以省下。JSON 文件在同目录整体替换，数据库则在一个事务内提交这些具体行。[行映射](../src/main/java/researchradar/HistoryRows.java) · [逐次写入断言](../src/test/java/researchradar/PostgresIncrementIT.java)

主键允许同一来源有快照 0 和 2；Java 列表的第二个位置却是 1。如果 SQL 只按 n 排序再丢掉 n，编号 2 的证据可能被错误解释。回读在保留原始编号时先查连续性，Java 再查每个时期的引用与元数据身份。连接用 try-with-resources 管理；自动提交关闭后，异常路径可以撤销同一事务内已经成功的多条 SQL。锁等待或执行超时发生在 COMMIT 之前；如果 COMMIT 已发出却没有收到回复，重新读取数据库才能核对实际结果。本版的运行记录与简报也各有自己的发布结果。

在可丢弃的测试库用 `./mvnw -Ppostgres -Dit.test=PostgresIncrementIT verify` 逐项练习。要改变观察状态，可修改测试中的标题或固定时钟并重跑。要调整等待预算，同时查看 HistoryDatabase 中的 SET LOCAL、DatabaseCommand 的驱动读超时以及超时测试中的耗时断言。

## V0.2.0 · 同一份历史怎样拆成多张表，再原样读回？

**从磁盘文件到服务。** 读取本地 JSON 时，Java 打开路径、解析整棵树，并在文件锁内替换历史。使用 PostgreSQL 时，后台的 postgres 进程拥有数据文件，负责权限、锁及崩溃恢复。`psql` 是终端客户端，Java 的 pgJDBC 是另一种客户端。一个服务可承载多个数据库，一个登录角色可以获得不同库的不同权限。应用连接库后，在项目 schema 里访问表。复验时，一个普通角色分别拥有迁移库和测试库，测试再按用例分配 schema。

**从对象到行。** 一个候选有多个来源，每个来源有自己的快照表。设同一来源在四轮中依次见到 A、B、A 和 A+B。只需存两份元数据，四个时期各引用 `[0]`、`[1]`、`[0]`、`[0,1]`。最后一个时期有两个快照，快照 A 又属于多个时期，这就是多对多关系。`period_snapshot(g,s,p,n)` 中每行代表一次关联。复合外键要求时期和快照都属于同一组同一来源；即使另一来源也有编号 1，也不能借用。主键唯一确定一行，另设 UNIQUE 防止相同的来源原始 ID 在同组占两个位置。PostgreSQL 为主键和唯一约束建立唯一索引，用来定位行、检查重复。返回列表仍需显式 ORDER BY。

**从一段 SQL 到一个 JDBC 调用。** `CREATE TABLE` 定义列和约束。`INSERT INTO ... VALUES (?, ...)` 保留参数位置，PreparedStatement 负责把编号、文本、换行和引号作为值绑定。Connection 代表一个数据库会话，ResultSet 是 SELECT 的结果游标，先调用 next() 再读取列。try-with-resources 在正常和异常路径都关闭语句和结果集，命令结束时关闭连接。`UPDATE migration_state SET imported=true WHERE singleton` 仅在回读成功后执行。可以在 psql 中执行以下查询，亲眼查看同一快照在哪些时期出现。

~~~sql
SELECT g, s, p, n
FROM research_radar.period_snapshot
ORDER BY g, s, p, n;
~~~

**用一次失败理解 ACID。** 输入有一条旧记录的标题含 NUL 时，服务端会拒绝将该值放进 text 列。此时候选、快照、时期和声明可能都已写入。关闭自动提交，把所有写入和核对置于一次事务，rollback 使这些行全部撤销（原子性）。外键与 Java 构造约束共同维持合法历史（一致性）。导入者在状态行上排队，后到者会看到先到者的提交（隔离性）。数据库按其持久化配置将提交写入预写日志，支持崩溃恢复（持久性）。再次运行时先比较完整的目标，重复执行的最终状态相同，称为幂等。冲突会指出该目标已经保存了另一份历史。

**选择哪些值放入 JSONB。** 多标题、多描述、版本关系和出版精度属于一次快照，按数组存放有明确次序。`2020` 与 `2020/2021-02` 均保留精确原文。数据库可以重排对象字段，原始 JSON 的空白属于输入文件；领域核对逐项比较字段值和列表顺序。另一方面，快照属于哪个来源、时期引用哪个编号，需要数据库能够约束的行和列。Java Instant 还可区分同一微秒内的多次观测，所以时期用 epoch 秒与纳秒分别存储。试着在公开样本中只改链接的主机大小写，再导入同一个 schema，可观察原文冲突。修改映射时同步检查 HistoryRows、schema.sql、read.sql 和真实集成测试。[公开样本](../src/test/resources/researchradar/db/history-v2.json) · [操作步骤](../README.md#在本机迁移一份历史)

## V0.1.8 · 早上八点的一轮扫描如何完成？

1. **操作系统启动一个批处理。** launchd 或 cron 根据本地日历启动 shell，shell 启动 JVM，Java 查两个来源、写文件然后退出。长期运行的服务会驻留以等待下一次工作。本项目只需操作系统决定下次唤醒的时间。机器睡眠、关机或用户会话不可用会影响实际触发，验收以真正的启动记录为准。
2. **Shell 先找到同一份历史。** 相对路径 `data/history-v2.json` 从当前工作目录解释。定时器的初始目录可能和终端不同。脚本先定位自己，再用绝对路径选择 JDK、JAR，切到项目或 `RADAR_WORK_DIR`。带空格的路径放在双引号中，shell 才会把它作为一个参数交给程序。
3. **把执行过程与阅读材料对上。** 文件描述符 1 是标准输出，2 是标准错误。脚本把它们分别重定向到两个文件，最后一个 Java 命令的状态交回调度器。运行结束后立即执行 `echo "$?"` 可看到刚结束的命令状态。控制台日志适合查失败页和退避过程，运行 JSON 适合查计数和提交边界，Markdown 适合看今天值得打开的链接。
4. **区分三个时刻。** 北京时间 08:00 对应当天 UTC 00:00；其他时区按其当地偏移换算。UTC 查询窗口长度固定为 168 小时。启动和结束时间来自本次执行的时钟，资源的 created 来自平台；复验时可以把窗口设到过去，启动与结束仍是今天。
5. **练习判断部分成功。** 假设 A 首次出现，本轮保存成功，随后报告目录遇到写入错误。脚本返回非零，JSON 中仍能看到新增 1。空间恢复后，同样的输入会显示历史重复 1。若把第一次运行简单记成「未保存」，研究者将期待第二次重新出现首发简报。另一种情况是预算截断，已取得的数据可以成功提交，仍应阅读覆盖分母及限制。

要验证这两种边界，可运行 `./mvnw -Dtest=SourcesScanTest,DailyScriptTest test`；要调整简报显示，先改 ResearchBrief，再核对测试直接读取到的 Markdown。[脚本及使用方法](../README.md#每天运行与阅读结果) · [本轮复审报告](reports/V0.1.8.md)

## V0.1.7 · 第二次看到同一份数据，应该保存什么？

**从一条记录开始。** 设 Zenodo 返回同一 DOI 的两个标题、一段描述和一条版本关系。Java 的 `DatasetCandidate` 把它们放在一个对象里。控制台用斜杠连接标题方便阅读，存储层直接拿到标题列表。这样即使某个标题本身包含斜杠，读回时两个标题的边界依然清楚。`record` 固定字段引用，`List.copyOf` 让调用者无法通过列表修改已经交付的结果。

**观察一次 JSON 往返。** 保存时 Jackson 依次读取记录的组件，把出版原文及精度写成对象，把标题和版本关系写成数组。列表命令执行相反方向的转换，调用构造方法验证字段、身份及编号。年份 `2020` 与范围 `2020/2021-02` 都是原文字符串。ISO 时刻单独映射为 `Instant`，纳秒也能保留。改动映射时可运行 `./mvnw -Dtest=CandidateHistoryStoreTest test` 检查往返结果。

**沿四轮扫描读快照。** 假设每轮都命中同一条 Zenodo 记录。前两轮的元数据都是 A，第三轮读到 B，第四轮又读到 A。磁盘快照表只含 A、B 两份内容；时期依次引用编号 0、1、0。第二轮延长第一个时期的最近确认时间。若第三轮 DataCite 也返回相同 DOI，它会新增自己的来源证据。换一个词命中同一组只会改变本轮推荐理由。

**三个日期分别回答什么？** 平台的 `created` 说明记录何时进入对应的仓储或 DOI 索引。First Seen 与 Last Seen 分别说明本程序何时首次和最近观测到它。在今天复查上周的固定窗口，两个发现时间都来自今天的运行时钟。每个时期存两端时刻，期间没有执行扫描的日子仍然没有观测证据。

**为什么需要格式版本和原子替换？** 旧 Properties 只有六字段；迁移工具可保留旧描述的原文，却无法从发布日期反推出第一次扫描的时间。新版读取器先核对格式号，再检查一个时期引用的编号是否指向本来源快照。写历史时锁覆盖整个读改写步骤，两位写入者才能分别看到前一次的结果。中途遇到坏文件、锁冲突或临时文件写入错误时，原目标仍可核查或恢复。可在临时目录先运行 `--save-demo`，再两次运行 `--import-legacy`，用 `--list-candidates` 核对旧条数、六个字段和未知时间。[开发报告和逐轮证据](reports/V0.1.7.md)

## V0.1.6.1 · 收到 200 之后，为什么仍会超时？

一个 GET 从建立连接开始，随后收到响应头，最后才收齐正文。Java 读到 200 时可能只有前几个字节可用。若最后一块一直没有到达，`Future.get` 会在约定的时限抛出超时。DataCite 文档另外描述了一种由服务器明确返回的 400 错误。这两条路径需要不同证据，诊断表记录状态、已接收字节、例外类型和耗时。[DataCite 超时说明](https://support.datacite.org/docs/what-can-i-do-if-i-receive-read-timeout-reached-errors-while-paging-through-datacite-doi-metadata-using-the-rest-api) · [固定窗口实测](reports/V0.1.6.1.md)

**重试应重复哪一件事？** 设第 2 页第一次返回 503，随后再次请求成功。读取同一 URI 的 GET 是幂等操作，重复读取不会写入资源。平台可以在两次读取之间更新索引，所以程序只使用收齐并成功校验的那份响应。若把“添加候选”也包进重试，局部追加后失败可能导致重复。这里重试仅包住 GET，之后才解析和分组。[采集控制](../src/main/java/researchradar/SourcesScanCommand.java)

**为什么不立刻再发？** 429 表示服务端限流，502、503、504 或客户端超时可能是一过性故障。默认退避依次为 0.5、1、2 秒，按该来源已经用掉的重试次数计算。合法 Retry-After 可以是秒数或 HTTP 日期，它规定服务器要求的最早重试时刻。程序取它与本地退避的较长值；若超过单次等待 10 秒或用完来源剩余时间，就停止。400、JSON 结构错误、跳页、整页重放具有不同的处理办法，例如检查参数或核对平台结构，盲目重发会消耗访问额度。[HTTP Retry-After](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.2.3)

**自己算一次预算。** DataCite 最多 20 个逻辑页，每页只允许一次额外尝试，整来源另有 3 次额外额度，因此最多 23 个应用层 GET。若第 2、5、8 页已各重试一次，第 9 页首次返回 503 时，逻辑页计到 9、尝试计到 12，整批会退出分组。总时限为每来源 180 秒；剩余 4 秒时，原本最长 30 秒的请求只能再等约 4 秒。HTTP 日期按现实中的 UTC 解释，耗时用单调时钟测量，复现历史查询不会把重试日期倒拨。[可控时钟及回环测试](../src/test/java/researchradar/RequestBudgetTest.java)

**读一次边界报告。** 已见的 10 个不同 ID 恰好等于平台精确总数 10，但第十页还有 next。仅做除法会得到 100%，链接却要求再取一页。报告同时展示预算停止与分页证据冲突，保留组内已经取得的发现。调整策略时可先运行 `./mvnw -Dtest=RequestBudgetTest,SourcesScanTest test`，再运行完整构建。[集成用例](../src/test/java/researchradar/SourcesScanTest.java)

## V0.1.6 · 沿一次命令读懂分页和身份

1. **先看调用者能依赖什么。** 首页调用者仍执行 `fetchFirstPage(keywords, window)`。新调用者需要知道请求哪一页、下一页是否可信，因而使用 `fetchPage(keywords, window, number)`。两个实现各自声明多页容量。循环只调用接口方法，Java 运行时会选中真实对象的实现。这让 DataCite 的 50 条分页和原有 25 条首页可以并存。[接口](../src/main/java/researchradar/DatasetSource.java)
2. **沿一次翻页看数据流。** 假设 DataCite 返回的 next 只带 `page[number]=2`。适配器从中取出 2，共享策略核对上次请求是第 1 页，客户端用同一个词表、窗口和排序重新构造 URI。读完第二页才发现 JSON 截断时，该端两页的候选均不会进入分组。另一个来源有独立的批次和十页预算。[采集循环](../src/main/java/researchradar/SourcesScanCommand.java)
3. **把业务规则放进构造器。** 创建时间决定能否核验窗口，标题用于匹配，来源 ID 是追溯记录的起点。构造器检查这些字段并复制集合。空串表示 DOI 缺失，非空值须通过平台元数据字段的外形检查。检查包括控制字符及孤立代理项；一对合法代理项可以代表一个补充平面字符。确认某 DOI 已注册需要注册机构证据。[领域模型](../src/main/java/researchradar/DatasetCandidate.java)
4. **亲自算一个 Map 的键。** `10.987/Test.1` 与 `10.987/test.1` 对应同一字符串键；`10.987/Ä` 与 `10.987/ä` 得到两个键。Java record 会用字段值实现 `equals` 和 `hashCode`。程序为 DOI 和缺 DOI 的来源身份定义不同的 record 类型，避免一个平台 ID 碰巧长得像 DOI 而产生误合并。[比较规则](../src/main/java/researchradar/DoiIdentity.java)
5. **再算组内成员。** 固定用例中，Zenodo 和 DataCite 各发现了一次 Test.1，只有 Zenodo 的标题命中两个词。用 `computeIfAbsent` 找到组列表再追加成员，便保留了两个来源的原文和理由。若只保存第一条，另一个渠道的不同题名、日期或版本关系便会丢失。来源内出现冲突时可以分别查看各自声称的 DOI。[组与成员](../src/main/java/researchradar/CandidateGroups.java)
6. **沿版本关系读证据。** 用例中 test.1 和 test.2 共享概念 test.0，索引还收录了 test.0 自身，并声明 `HasVersion → test.1`。纸上画三个 DOI 节点，再画有方向的边。概念 DOI 描述一系列版本；每条记录的创建时间描述相应平台的事件。要断定历史上新增了哪个版本，还需要跨时间观测。[带两页响应的可运行用例](../src/test/java/researchradar/SourcesScanTest.java)

修改页容量时可先运行 `./mvnw -Dtest=SourcesScanTest test`，观察实际请求参数断言。修改 DOI 比较时运行 `./mvnw -Dtest=DatasetCandidateTest test`，再以完整构建核验旧命令。研究主题通过运行目录的 `config/keywords.txt` 调整。

## V0.1.5 · 从两种 JSON 到同一段 Java 循环

在 `Main` 中找到 `--preview-sources`。入口创建两个对象，一个内含 `ZenodoClient`，另一个内含 `DataCiteClient`。命令把循环变量声明为 `DatasetSource`，然后写一次 `source.fetchFirstPage(keywords, window)`。Java 编译器根据接口检查参数和返回类型，运行时根据当前对象选择实际方法。这就是这个命令用到的多态。[入口](../src/main/java/researchradar/Main.java) · [循环](../src/main/java/researchradar/SourcePreviewCommand.java)

**适配器做了哪一步翻译？** 打开两个固定首页，沿第一个元素读进去。Zenodo 的 `id` 是 `001`，DataCite 的 `id` 是 `10.99999/version.a`。这两个值进入统一模型的 `recordId`，各自的 DOI 拼写进入 `doi`。DataCite 的 `relationships.client.data.id` 给出 `cern.zenodo`，所以它的发现渠道是 DataCite，负责登记的仓储账户是 Zenodo 的账户。平台 DTO（数据传输对象）贴近某个 API 的表达方式，领域模型则回答读者关心的“在哪里发现、是什么资源、哪一版本”。适配器负责建立两者之间的映射。[Zenodo 样本](../src/test/resources/preview/zenodo.json) · [DataCite 样本](../src/test/resources/preview/datacite.json)

**组合与继承。** `ZenodoSource` 持有一个客户端，调用它发 HTTP，再解释返回的 JSON。这种“对象持有协作者”的关系叫组合。类继承意味着子类承接父类的类型和实现。这里的共同点是“能交付首页”，Java 接口足以表达这种能力，客户端仍各自负责查询参数。测试可以给适配器传入指向本机端口的客户端，调用方无需改代码。[两个实现](../src/main/java/researchradar/ZenodoSource.java) · [回环验证](../src/test/java/researchradar/SourcePreviewTest.java)

**为什么同题名仍有两条？** 合成 Zenodo 首页中的 `001` 和 `002` 题名相同，也共享 `conceptdoi`。两条记录的自身 DOI 分别指向版本 A 与 B。DataCite 首页里的概念 DOI 还用 `HasVersion` 指向版本 A。试着画三行，每行一个 DOI，再画一条带方向的关系线。报告只在两个来源出现同一个自身 DOI 时输出一对，因此这一组输入只得到一对，同时保留其他候选。[版本关系例子](https://support.datacite.org/docs/connecting-versions-with-related-identifiers)

**怎样安全地修改现有系统？** 从 V0.1.4 回归集开始，把两个入口确实共用的整页校验提取成方法，保留旧命令的测试。再给新接口写能区分两种行为的样本，例如用不存在的闰日检查预览仍能展示原文及“无法可靠解释”。Java 的 record 固定字段引用，`List.copyOf` 还会隔离传入的可变列表。模型测试清空输入集合、尝试修改返回列表，分别检查这两层保护。[模型与日期测试](../src/test/java/researchradar/DatasetCandidateTest.java)

可以先预测把样本的第二个标题改成 `Code`、第三个改成 `Review` 会怎样影响命中。编辑临时副本或开发分支的样本后，运行 `./mvnw -Dtest=SourcePreviewTest test` 观察哪个计数断言变化。调整某个平台字段时从相应 Source 入手，调整两个来源共同的匹配规则时从 `DatasetFilter` 入手。发布前再运行 `./mvnw clean package`，用 all JAR 检查实际命令。[实测及命令](reports/V0.1.5.md)

## V0.1.4 · 同一个数据集为什么会出现在两个 API 中

### 从一个 DOI 找到两个来源

Zenodo 是仓储平台，作者在那里提交文件、维护版本，读者通过记录页面取得数据。DataCite 是 DOI 注册机构，其公开 API 索引各仓储提交的元数据。DataCite 列表可能同时出现 Zenodo、Mendeley Data 等仓储的条目。`relationships.client.data.id` 标识负责登记的仓储账户，因此在 DataCite 的响应里看见 `cern.zenodo` 是预期现象。[DataCite 公开 API](https://support.datacite.org/docs/rest-api) · [账户筛选说明](https://support.datacite.org/docs/api-queries)

DOI 是对象的持久标识符，由前缀和后缀组成。实测中，Zenodo 记录号 `24735540` 和 DataCite 资源 ID `10.5281/zenodo.24735540` 采用不同的标识方式。两边元数据的 DOI 和题名一致，可以把这次观察追溯到同一版本。另两条真实结果的题名完全相同，但一条是概念 DOI，另一条是版本 DOI，元数据用 `HasVersion` 和 `IsVersionOf` 把二者关联起来。仅按题名合并会抹去这层关系。[DOI 基金会说明](https://www.doi.org/the-identifier/what-is-a-doi/) · [本轮双端实物核对](reports/V0.1.4.md)

### 先认清对象、数组和关系

Zenodo 的一页记录在 `hits.hits` 中，每个元素的 `metadata.title` 就是标题字符串。DataCite 顶层的 `data` 是数组，其中每个元素包含 `id`、`type`、`attributes`，还可以带 `relationships`。一个资源的 `type="dois"` 说明它由 DOI 端点表示，科研资源类型要再向内读取 `attributes.types.resourceTypeGeneral`。

打开合成首页的第一条记录。`titles` 数组的第一项是中文主标题，第二项含 `CODE REVIEW`。`descriptions` 数组的第二段含“持续集成”。Jackson 的 `path` 逐层访问对象属性，`for (JsonNode entry : array)` 逐项读取数组。解析器保留每一段非空白原文，`List.copyOf` 让预览记录持有独立的只读列表。第二条记录的两个标题恰好分别为 `code` 和 `review`。在同一段内查找才能避免把两个标题拼成一个原文里没有的短语。[合成首页](../src/test/resources/datacite/first-page.json) · [映射实现](../src/main/java/researchradar/DataCiteResponseParser.java) · [逐段筛选](../src/main/java/researchradar/filter/DatasetFilter.java)

### 什么时间可以用来筛选，什么时间可以用来展示

`created` 记录系统创建 DOI 记录的时刻。`registered` 记录 DOI 在全球 Handle 系统登记的时刻。若先建草稿再公开，两次操作可能相隔很久。Java 的 `Instant` 适合比较这些带偏移的时间点。入口只读一次时钟，将结束时刻截到毫秒，解析器和请求都沿用从该时刻回溯 168 小时的闭区间。[官方日期定义](https://support.datacite.org/docs/what-is-the-difference-between-the-created-and-registered-date-in-the-datacite-rest-api)

“2020 年 3 月出版”只告诉我们月份。写成 `2020-03-01` 就额外断言了出版日。`DataCiteRecord.Publication` 将字段名和原文放在一起，例如 `("dates[Issued]", "2020-03")`。实测首页的 `published` 可以是 `null`，同一条记录的 `dates` 数组中仍有 `Issued`。按原始 Issued、published、publicationYear 的顺序取值，全缺时让展示层显示“未提供”。`registered`、采集日和当前年份都不能替作者补上出版信息。[预览记录](../src/main/java/researchradar/DataCiteRecord.java) · [日期测试](../src/test/java/researchradar/DataCiteResponseParserTest.java)

### 在两个真实实现之间寻找接口

两个客户端都需要匿名 GET、超时取消、恢复中断标志和检查 HTTP 状态，因此各自持有一个 `MetadataHttpClient`。这是对象组合。它们也都使用一组引号短语和同一个 `created` 范围，可以共享 `KeywordQuery`。两边的类型参数、页号参数和响应布局各有官方定义，分别写在平台客户端与解析器中。

接口适合表达调用方实际需要的操作。例如，未来的汇总页面若只关心“按词表与窗口取得首页及跳过原因”，可以调用一个只读 `DatasetSource<R>`。Zenodo 和 DataCite 的实现分别把外部 JSON 映射为自己的 `R`，承担适配器职责。调用方通过相同的方法请求首页，由运行时选择实际来源，这就是多态。若只看过 Zenodo，容易把“必有完整出版日、结果一定可入库”写进接口。第二个来源提供了直接反例，也给出了合适的共享边界。[架构建议及草案签名](reports/V0.1.4.md)

### 亲手验证一次只读操作

先在项目根目录运行以下测试。第一条命令只执行 DataCite 的三个测试类，第二条会严格编译项目、执行全部回归并生成可执行包。若要观察自定义词表，在另一个工作目录放入 `config/keywords.txt`，用 JAR 绝对路径运行预览。观察同一窗口内的候选总数、首页实收和本页命中各回答什么问题。

~~~sh
./mvnw -Dtest=DataCiteClientTest,DataCiteResponseParserTest,DataCiteScanCommandTest test
./mvnw clean package
java -jar target/research-radar-0.1.4-all.jar --scan-datacite
~~~

命令测试让子 JVM 在 JUnit 的临时目录中启动。即使目录里放着无法解码的历史，预览仍能返回有效结果。另一项测试预先写入带固定换行的合法六字段历史，执行后比较每个字节并检查锁文件。这样既能观察写入内容，也能发现仅为了保存而创建的锁。[命令测试](../src/test/java/researchradar/DataCiteScanCommandTest.java)

## V0.1.3 · 数据集有标题，却没有描述

### 从一条真实诊断修订构造规则

最早的三条模拟数据都写了介绍，构造方法也要求描述含有非空白文字。V0.1.2 的一次真实扫描有三条记录因描述被跳过。此时筛选器还没读到标题。要判断这个约束是否过严，可以看固定样本 `105`，它有合法的身份、类型、日期和链接，标题本身就包含 `Software engineering`。让它进入筛选只需要把描述改为可选。[固定样本](../src/test/resources/zenodo/recent-page.json) · [本轮同输入实验](reports/V0.1.3.md)

**不变量**是每个已成功构造的对象都满足、在其生命周期内持续成立的条件。在 `Dataset` 中，ID、标题、来源都含有非空白文本，日期和地址都有值。描述可以没有内容，读取它总能得到一个 `String`。`final` 字段在构造时完成赋值，`hasDescription()` 直接从该字符串判断是否有描述。新增一份布尔状态会带来让两个值保持同步的额外责任。[领域对象](../src/main/java/researchradar/model/Dataset.java)

### 四种输入如何变成一个可读的值

| 平台描述输入 | 在 Java 一侧观察到的情况 | 对象中的值 |
| --- | --- | --- |
| 整个键省略、显式 `null` | Jackson 分别读到缺失节点和空值节点，解析器向构造方法传 `null` | `""` |
| `""` | 一个长度为 0 的字符串对象 | `""` |
| `" \t\n　"` | 字符实际存在，`String.isBlank()` 为真 | `""` |
| `"  <p>日志</p>\n"` | 含正文，解码后的首尾空白、换行及标签都属于原文 | 完整原文 |
| 数字、布尔值、数组或对象 | JSON 提供了类型错误的值，解析器可以指出错误字段 | 跳过这条候选，继续处理同页后续记录 |

`null` 表示没有对象可供调用，`""` 本身是字符串，可以安全地调用 `contains`。构造方法先判断 `description == null`，Java 的 `||` 会在左侧为真时跳过右侧的 `isBlank()`。有非空白字符就保存输入原文，连首尾空格也保留。解析器先区分 JSON 类型，避免把 `42` 或数组里的文本送进匹配器。这两处检查各自使用了所在层才有的信息，是这次修改中的防御性编程。[解析器](../src/main/java/researchradar/ZenodoDatasetParser.java) · [字段变体测试](../src/test/java/researchradar/ZenodoDatasetParserTest.java)

### 一处领域规则如何影响筛选、展示和磁盘

先查谁创建对象，再查谁读取字段。解析器、历史读取器和模拟入口都会调用同一个构造方法。改动前，生产代码里直接读取 `getDescription()` 的地方有三处。

1. `DatasetFilter` 用 `Locale.ROOT` 统一大小写，按词表顺序在标题或描述里找连续子串。任何有效关键词至少有一个字符，在空串里一定找不到。缺少描述时，能否入选就取决于标题，两条都缺描述的记录可以得到不同结果。
2. `Main.formatDataset` 同时为扫描新增详情和历史列表排版，在字段为空时打印“描述：未提供”。如果把提示写入对象，用户搜索“未提供”就可能命中一批没有正文的记录。回归测试专门把这个词设为条件，也加入了一条作者确实写了“未提供”的记录，验证后者能按原文匹配。[筛选测试](../src/test/java/researchradar/filter/MultiKeywordFilterTest.java)
3. `DatasetStore` 用 `setProperty` 把描述连同另外五个属性一起写入。以 `dataset.2.description=` 为例，等号右侧长度为零，读回仍是 `""`。如果整行被删，`getProperty` 返回 `null`，读取器会在构造对象之前报告具体缺少的键。新程序因此既能读旧历史，也能发现文件损坏。[历史兼容性回归](../src/test/java/researchradar/store/DatasetDescriptionStoreTest.java)

### 亲手复核一次字段变更

在项目根目录执行 `./mvnw -Dtest=ZenodoDatasetParserTest,MultiKeywordFilterTest,DatasetDescriptionStoreTest,ZenodoScanCommandTest test`。想观察筛选与保存的区别，可在测试专用的 `recent-page.json` 第五条中分别试用含 `software engineering` 和不含任何启用词的标题，再运行 `firstScanRequestsOnePageAndSavesOnlyLocalMatches`。两种标题都能产生有效对象，只有前一种能进入新发现。测试里的预期数按仓库原样本写定，练习时可先预测哪条断言会变化。恢复样本后用 `./mvnw clean package` 核对全套测试。

本次真实扫描中，3 条缺描述的有效记录有 2 条凭标题入选，1 条被筛选排除。再看固定响应，两个版本面对相同输入，`105` 的身份、标题和日期都相同，只有新版接受其缺失描述。这种对照给出了修订早期设计的可复查依据。[固定实验与真实证据](reports/V0.1.3.md)

## V0.1.2 · 从一份词表追踪到一条新发现（对应当时版本）

### 改哪份文件，什么时候生效

原文演示的 `software engineering` 是写在 Java 类中的常量，修改后要重新编译并打包。扫描把可调整的研究词汇移到了 UTF-8 文本里。若你手中只有 JAR，在启动目录创建 `config/keywords.txt`，每行写一个词或短语，保存后再次执行 `--scan-zenodo` 即可。想更换随软件分发的默认词表，则编辑源码树中的资源并重新打包。两种位置适合不同的修改周期。[默认词表](../src/main/resources/researchradar/keywords.txt)

`ClassLoader` 按资源名在运行时类路径（classpath）查找内容。Maven 执行 `process-resources` 时，把 `src/main/resources/researchradar/keywords.txt` 复制为 `target/classes/researchradar/keywords.txt`。打包插件把类目录装进普通 JAR，Shade 再把项目和运行依赖装进 all 包。代码用 `getResourceAsStream("researchradar/keywords.txt")` 取得字节流，严格按 UTF-8 解码。JAR 内的条目可直接从流中读取，程序可以在没有源码树的目录运行。[读取实现](../src/main/java/researchradar/KeywordConfig.java) · [Maven 默认目录布局](https://maven.apache.org/guides/introduction/introduction-to-the-standard-directory-layout.html)

在项目根目录做一个拆开检查的练习，下面的最后一条命令只把词表打印到终端。

~~~sh
./mvnw clean package
jar tf target/research-radar-0.1.2-all.jar | grep 'researchradar/keywords.txt'
unzip -p target/research-radar-0.1.2-all.jar researchradar/keywords.txt
~~~

### 为什么既用 List 又用 Set

假设配置依次写有 `Code Review`、`technical debt`、`CODE REVIEW`。加载器按行用 `List` 保留输入顺序。筛选器把去掉首尾空白的词按 `Locale.ROOT` 转为小写作为键，用 `LinkedHashMap.putIfAbsent` 记下第一次出现的拼写。得到的只读列表是 `[Code Review, technical debt]`。这个顺序也用于构造查询和解释结果。运行中的词表是快照，用户编辑文件的影响从下次扫描开始。

现在令记录 A 的标题含有 `code review`，描述含有 `technical debt`，记录 B 只有描述命中 `code review`。外层循环按列表顺序访问 A、B，内层对每个词检查“标题包含或描述包含”。A 产生一个带两个原因的结果，B 产生一个带一个原因的结果。如果 A 下一页又出现一次，存储依次收到 A、B、A，原来为空的历史会新增两个、重复一个。逐词统计中的 `Set` 让每个 ID 在一个词下只计一次，于是 `Code Review` 为 2，`technical debt` 为 1，命中的不同 ID 共 2 个。[筛选实现](../src/main/java/researchradar/filter/DatasetFilter.java) · [逐词计数与新增详情](../src/main/java/researchradar/ZenodoScanCommand.java)

### 为什么要先处理检索语法，再做 URL 编码

假设一行写的是 `CI "log" & review`。程序先用反斜杠保护原文里的双引号，组成查询短语 `"CI \"log\" & review"`。原文自身的反斜杠要先写成两个，以免它改变紧随其后的引号。圆括号把所有短语组成一个 OR 组，再用 AND 对整组限定创建时间。这样配置中的括号、星号、冒号、OR 等字符都留在短语内部。

第二步解决 URL 的参数边界。`q` 的值只编码一次，内部的 `&` 变成 `%26`，字面加号变成 `%2B`，程序另外添加的 `&size=25` 则是一个独立参数。回环测试从服务器收到的原始查询串拆出五个参数，对 `q` 解码一次，逐字比较短语、转义、括号和两端时刻。Zenodo 仍会对短语做索引分析，本地的 `String.contains` 则直接比较标题或描述内的连续字符。[查询与编码用例](../src/test/java/researchradar/ZenodoScanCommandTest.java) · [搜索指南](https://help.zenodo.org/guides/search/)

### 119/119、51/116 分别能回答什么

本次五个响应中看到了 119 个不同候选，平台一直报告总数 119，所以**候选覆盖率**为 119/119。三条缺少有效描述，116 条进入本地筛选，其中 51 条字面命中。51/116 表示有效输入的筛选通过比例。研究者还要判读数据内容和预先定义的主题，才能评价结果是否相关。[本次观测与逐词统计](reports/V0.1.2.md)

| 指标 | 分子 / 分母 | 怎样取得依据 |
| --- | --- | --- |
| 平台候选覆盖率 | 已取得的不同候选 ID / 同一查询可核实的精确平台总数 | 页响应、ID、相容的总数。分母为 0 时比例不适用 |
| 检索查准率（precision，检索中也称准确率） | 返回的不同记录中人工判定相关的数量 / 返回的不同记录数 | 先确定评价的是平台候选还是最终筛选结果，再按同一相关性标准标注 |
| 检索召回率（recall） | 系统找到的相关记录数 / 评价范围内全部相关记录数 | 需要含漏检项的独立参照集，并固定时间窗、来源与纳入条件 |
| 分类准确率（accuracy） | 正确判为相关和正确判为不相关的记录数之和 / 全部已标注记录数 | 需要同时标注入选和排除的评价样本 |

### 用自己的研究问题改进词库

词表扩大会让更多主题进入候选集合。比如研究目标是“用于验证代码智能体的测试数据”，一个数据集可能只在工具安装说明里提到 GitHub Actions，字面命中却与研究目标相距很远。另一方面，过窄的固定短语也会漏掉使用其他措辞的相关工作。18 个起始短语的价值要用实际样本检验。

1. 先写明什么样的数据集算相关。保留每轮词表、UTC 窗口和分页覆盖状态，对命中记录抽样或逐条标注，记录误匹配发生在哪个字段。
2. 对照新增详情里的逐条原因，区分某个词独自找到的相关样本和多个词共同找到的样本。对已知漏检的数据集核查其元数据用词及排除原因，据此考虑新增同义短语或收窄宽泛词。
3. 用固定候选样本比较不同词表的本地效果，用独立标注的窗口评估检索查准率和召回率。保持相同页数预算，另外记录是否截断。查询扩大到超过预算时，即使平台匹配更多，排在较后页的相关记录也可能没有机会进入本地筛选。

## V0.1.1 · 从一张结果页到一次完整的保存（对应当时版本）

### 为什么还要请求第二页

上一版固定窗口里，Zenodo 报告 61 个候选，程序读取了前 5 条。API 把一个搜索结果拆成较小的页，使一次响应的大小可控。读取第一页只能看到当页的数组。**Page** 是从 1 开始的页号，**Page Size** 是每次请求允许返回的最多条数，**Total** 是服务器在处理这次查询时给出的候选总数。最后一页可以少于 Page Size。

这次真实扫描的 Total 为 60。把每页容量设为 25，三次请求的数组长度依次为 25、25、10。三页的 60 个 ID 全部不同，标题或描述中有连续短语的共 21 条。60/60 衡量这一次查询的候选覆盖。若要知道软件工程领域所有相关数据集中有多少被找到了，还需要包括漏检记录在内的独立参照集。[真实扫描明细](reports/V0.1.1.md)

### 一次扫描只读一次钟

`Main` 在进入扫描前执行一次 `Instant.now()`，生成精确到毫秒的截止点。向前减 168 小时得到起点。三个 GET 的 `created:[起点 TO 终点]`、每条记录的本地时间检查和报告都引用这个窗口。若为每一页重新取当前时间，第二页可能纳入第一页请求以后创建的记录，把原有记录往后挤，造成重复和漏读。固定边界能消除查询条件自身的移动。Zenodo 仍可能更新已有记录的索引，所以观察到的总数或相邻页的成员可能变化。

### 循环什么时候停，一共要花几次请求

从 `ZenodoScanBatch.collect` 的 `for` 循环读起。页号是本地整数，每次加一。上一页的状态、完整正文和分页信号都检查完毕，才会发下一次 GET。服务端链接只提供用于核对的页号，请求地址和查询条件每次都由客户端组装。这样可以控制目的地和每次扫描的网络成本。[分页循环](../src/main/java/researchradar/ZenodoScanBatch.java) · [查询构造](../src/main/java/researchradar/ZenodoClient.java)

| 假设刚收到第 1 页 | 下一步怎么决定 |
| --- | --- |
| 有 25 条，Total 为 26，省略了 next | 还有候选，构造第 2 页 |
| 有 25 条，Total 为 25，省略了 next | 结束，第 2 页没有需要核实的内容 |
| 有 25 条，Total 与 next 都缺失 | 再探测一页。空页和其他页一样占一个请求名额 |
| 有 3 条，next 合法地指向第 2 页 | 继续，短页也可能有下一页 |
| 是空页，但 next 仍指向第 2 页 | 报告矛盾，结束本次命令并保留原有历史 |

一个持续声称“还有下一页”的服务器可能永远不让自然条件成立。因此还有第二道终止条件，每次扫描最多 10 次 Records 页查询。若第十页仍需继续，程序保存这批已取得的记录，并标明有限覆盖。页号回退、跳号或重放整页时直接报错。单次请求仍有连接和完整正文的等待上限。遇到 HTTP 429 时本次结束，避免在页循环中反复请求。[Zenodo 匿名页容量](https://developers.zenodo.org/#records) · [限流说明](https://developers.zenodo.org/#rate-limiting)

### 两个集合怎样解释跨页重复

`datasets.addAll(page.datasets())` 把一页的有效列表接到批次列表尾部。第一页的末条和第二页的首条即使身份相同，进入业务筛选时仍有两次出现。另一个 `Set` 只统计原始候选中不同的 Zenodo ID。把业务列表与观察用的集合分开，就能同时回答“取了几条”“看到了几个 ID”和“重复命中了几次”。跳过的记录也有页号和页内序号，便于找回原始位置。

可以手算一个四次命中的例子。历史已存 A，第一页命中 A、B，第二页命中 B、C。磁盘里的 A 使本批遇到一次**历史重复**。在第一页刚加入的 B 使第二页遇到一次**跨页重复**。存储依次处理 A、B、B、C，新增清单为 B、C，重复数为 2。若第二个 B 有不同的标题，磁盘和报告都采用第一次命中的 B。只有整页成员与此前某一页全部相同时，分页器才会按重放中止。

### 为什么最后才打开历史文件

假设第一页已有 25 条有效记录，第二页只收到半个 JSON 文档。逐页写盘会留下已经改变的历史，可这次扫描并没有形成能够核对的批次。现在各页数据先留在内存中。获取或整页解析出错，异常携带失败页号返回。正常末页或明确的预算截断才让 `collect` 返回，随后筛选一次，存储在原有文件锁内读历史、按联合身份合并、关闭临时文件并原子替换。成功返回的 `SaveResult.newDatasets()` 就是本次报告的详情来源。网络等待阶段占用的文件锁时间为零。[扫描与保存的调用顺序](../src/main/java/researchradar/ZenodoScanCommand.java)

### 亲手核对预算边界

在项目根目录运行下面的测试。固定服务分别提供 Total 为 250 和 251 的输入。先预测第十页后两种报告的结束原因，再看测试对实际请求页号、覆盖率和磁盘总数的断言。想修改页数预算，可从 `ZenodoClient.MAX_PAGES` 入手，并用相应规模的固定样例同时验证自然末页和预算截断。匿名单页容量受平台规则约束。[分页测试](../src/test/java/researchradar/ZenodoPaginationTest.java)

~~~sh
./mvnw -Dtest=ZenodoPaginationTest test
cat target/surefire-reports/researchradar.ZenodoPaginationTest.txt
~~~

## V0.1.0 · 从构建到第一次持久化扫描（对应当时版本）

### 从项目根目录读懂 Maven

打开根目录的 `pom.xml`。POM 是 Project Object Model，Maven 从中读取构建同一个程序所需的坐标、依赖和插件。本项目坐标是 `io.github.2206113885:research-radar:0.1.0`。`groupId` 标识构件所属的组织或账号，`artifactId` 标识这个项目，`version` 标识这个构件的版本。Java 类的包名仍是 `researchradar`，JVM 用它定位 `Main`。

| 位置 | Maven 如何使用它 |
| --- | --- |
| `src/main/java` | 编译产品类到 `target/classes` |
| `src/test/java` | 编译测试到 `target/test-classes`，测试可引用产品类和测试依赖 |
| `src/test/resources` | 将固定 JSON 复制到测试类路径，供 `getResourceAsStream` 读取 |
| `target/surefire-reports` | 保存本次执行的逐项 XML 和按测试类汇总的文本 |
| `target/*.jar` | 保存普通构件和附加的 all 构件 |
| 进程工作目录的 `data/` | 保存用户历史，与 Maven 构建目录独立 |

`./mvnw` 是 Wrapper 启动脚本。它读 `.mvn/wrapper/maven-wrapper.properties` 中的发行包地址，第一次获取 Maven 3.9.11 时核验 SHA-256。之后可复用缓存。Windows 的入口是 `mvnw.cmd`。运行 `./mvnw -v` 可以看到实际使用的 Maven 和 Java。Wrapper 管理 Maven 版本，`maven.compiler.release=21` 则同时限制 Java 语法、可调用的标准库 API 和产出的字节码版本。[Maven Wrapper](https://maven.apache.org/tools/wrapper/)

### 一个 package 命令怎样产生两个 JAR

在项目根目录运行 `./mvnw clean package`。`clean` 是单独的清理生命周期，会删除 `target/`。随后 Maven 按默认生命周期走到 `package`。在这条路径上，resources 插件先复制资源，compiler 插件执行 `compile` 和 `testCompile`，Surefire 在 `test` 阶段运行测试。任一编译警告在 `-Werror` 下会阻止编译通过，测试失败也会阻止后续打包。只想改完一处就跑测试时，`./mvnw test` 即可。[Maven 构建生命周期](https://maven.apache.org/guides/introduction/introduction-to-the-lifecycle.html)

Jackson 是产品代码直接使用的**依赖**。我们声明 `jackson-databind` 的版本，它的 POM 又声明了 `jackson-core` 和 `jackson-annotations`。Maven 递归读取这些声明，将它们解析为**传递依赖**。JUnit 只出现在 `test` 范围。compiler、Surefire、jar 和 shade 则是 Maven 在构建过程中调用的**插件**。它们不随程序启动。

jar 插件把产品类打成普通 JAR。Shade 从普通 JAR 以及运行依赖中取出条目，生成另一个 `-all.jar`。它在 `META-INF/MANIFEST.MF` 中写入 `Main-Class: researchradar.Main`，因此 `java -jar` 能找到入口。运行时，JVM 还能在同一 JAR 内加载 `ObjectMapper`、`JsonNode` 和 JSON 核心类。可以用下面的命令观察差异。[Maven Shade 可执行 JAR](https://maven.apache.org/plugins/maven-shade-plugin/examples/executable-jar.html)

~~~sh
jar tf target/research-radar-0.1.0.jar
jar tf target/research-radar-0.1.0-all.jar | grep 'databind/ObjectMapper.class'
java -jar target/research-radar-0.1.0-all.jar
~~~

### 从 JSON 节点走到一个 Dataset

在固定响应中，外层 `{ }` 是**对象**，用键名查值。`hits.hits` 的 `[ ]` 是**数组**，按顺序存放候选。第一条的 `id` 写成数字 `101`，第二条写成字符串 `"002"`。把后一项转成整数会丢掉前导零。解析器先检查节点类型，整数直接取十进制文本，字符串保留原文。`null`、缺少这个键以及内容为 `" "` 是三种不同输入，在必填字段上都会得到诊断。[固定 JSON 样本](../src/test/resources/zenodo/recent-page.json)

`ObjectMapper.readTree(body)` 把网络收到的 JSON 字符串**反序列化**为一棵内存树，节点类型是 `JsonNode`。`root.at("/hits/hits")` 沿两个键读取数组。在每个元素中再沿 `/metadata/title` 读取标题。字符串转义在读树时解码，所以 JSON 的 `\n` 在 Java 描述里变成换行，转义引号成为一个普通引号。描述中的 `<p>` 和 `&amp;` 仍是原来的 HTML 文本。

**领域映射**发生在读树之后。解析器确认资源类型，将顶层 `created` 的时区偏移换算成 `Instant`，检查是否在窗口内。`metadata.publication_date` 单独交给 `LocalDate.parse`。最后用六个值构造不可变的 `Dataset`。样本中的闰日 `2024-02-29` 会照原文成为发布日期，即使记录是 2026 年才在 Zenodo 创建的。部分日期（如 `2024-02`）缺少“日”，程序会解释为何跳过这条记录。

这一层规则属于 Zenodo。`Dataset` 可以继续由模拟目录或旧历史构造，`DatasetFilter` 无需了解 JSON，`DatasetStore` 也无需认识 Jackson。解析器一次读取整页，先检查结构，再解释单条字段，这样网络错误页不会被误认作零发现。

### 两次扫描为什么得到不同的新增数

固定样本有 5 个元素。第 4 条是软件，第 5 条缺少描述，因此有效 3 条。标题或描述中有连续短语的只有 `101` 和 `002`。第 3 条把短语放在 `keywords`，本地筛选排除它。首次以空历史运行，两条都由 `DatasetCatalog.add` 加入。`DatasetStore` 收集这两个对象，在原子替换结束后返回只读清单。报告从清单既能数出“新增 2”，也能打印这两条的详细内容。

第二次执行时，存储锁内读到已保存的两个身份。两个 `add` 都返回 `false`，重复数变成 2，新增清单为空。若先在锁外读出“本地还没有”，再另行保存，期间另一个进程可能已写入该记录，显示的清单就可能失真。将清单的产生与历史合并放在同一个临界区，使报告对应本次真正在磁盘上提交的批次。

### 怎样知道测试真正执行了

`@Test` 标在测试实例的方法上。Surefire 启动 JUnit Platform，Jupiter 引擎发现这些方法并运行。`@ParameterizedTest` 配合 `@ValueSource` 会对每一份输入分别执行一次。`assertEquals` 比较具体结果，`assertThrows` 要求指定操作在异常类型上符合预期。断言失败会让本次构建失败。`LegacyRegressionTest` 的八个测试方法直接调用八个旧入口，每组内部原有的显式 `AssertionError` 同样能传回引擎。[JUnit 构建支持](https://docs.junit.org/6.0.3/running-tests/build-support.html)

- **单元测试**单独观察解析器。修改一个 JSON 字段后，核对哪一条被跳过及错误路径，其他记录继续处理。
- **集成测试**在 `@BeforeEach` 启动回环服务器，用正式传输读固定 JSON，再从 `@TempDir` 中的历史读回记录，同时比对标准输出、错误和返回码。`@AfterEach` 负责关闭服务。模拟服务让同一响应可以精确重放。
- **回归测试**描述测试的目的。旧的命令行、Locale、文件锁和超时行为在迁移后仍要成立。已有单元测试和集成测试都可以承担回归作用。全套测试串行运行，涉及全局状态的原测试仍在 `finally` 恢复原值。锁测试在单个用例内部创建真正的并发线程与子 JVM。

可先运行 `./mvnw -Dtest=ZenodoScanCommandTest test`，打开 `target/surefire-reports/researchradar.ZenodoScanCommandTest.txt` 查看执行数。做一个练习时，在样本第 3 条的描述中加入连续短语 `software engineering`，先预测哪些筛选、新增、重复和历史总数会改变，再运行上面的命令与输出比对。练习后恢复样本即可重跑全套测试。

## V0.0.5 · 从一条命令跟到响应正文（对应当时版本）

运行 `--fetch-zenodo` 时，Java 程序是**客户端**，主动向监听请求的 Zenodo **服务器**查询记录。HTTP 约定双方如何表达一次请求和响应。GET 表示读取资源。服务器可以在响应正文中列出文件链接，客户端只读取当前响应，到这里一次查询已经结束。

**先读地址。** URI 标识一个资源。这里使用的 HTTPS URL 还给出访问方式、主机 `zenodo.org` 和路径 `/api/records`。问号后是查询参数，等号连接名称和值，`&` 分隔两个参数。Zenodo 的 `q` 使用搜索语法，值里的双引号要求按短语匹配。URL 传输时，引号编码为 `%22`，空格编码为 `%20`。服务器解码后读到 `"software engineering"`。另两个参数指定数据集类型和页大小。若把整条 URL 一起交给 URLEncoder，结构分隔符也会被编码，服务器就无法按原意区分参数。

**再读请求。** `HttpRequest` 保存要送往哪个 URI、使用哪种方法、附带哪些请求头。请求头是协议元信息，`Accept: application/json` 告诉服务端所需的表示格式，`User-Agent` 携带项目名、版本和公开仓库地址。构造请求对象的过程只在内存中组装信息。真正管理连接和发送的是 `HttpClient`。收到的 `HttpResponse<String>` 将状态码和按 UTF-8 解码的正文分别提供给程序。

**沿着等待顺序调试。** 调用 `fetch()` 的线程同步等待，返回后 Main 才能继续打印。内部用 `sendAsync` 取得代表后台发送任务的 Future，紧接着执行带时限的 `get`。这样能对“头已到，正文卡住”也设上限。新连接建立最多等 10 秒，一次完整响应最多等待 30 秒，两段等待会重叠。主动等待超时会取消任务。若调用线程被中断，`get` 抛出 InterruptedException 并清除中断标志，客户端取消任务并用 `Thread.currentThread().interrupt()` 恢复标志，使上层还能观察取消意图。

**区分响应和传输故障。** 收到 HTTP 状态说明对端给出了协议响应。2xx 表示成功，200 是此次查询的正常状态。4xx 表示当前请求未获满足，如 400 表示请求有误，429 表示请求过于频繁。5xx 表示服务器处理失败，如 500 表示内部错误。连接失败、超时或中断也能让查询结束，此时可能连状态行都没有。Main 仅在完成状态检查后打印成功输出，调用它的 shell 可用退出码判断结果。

**观察 JSON 的层次。** JSON 用对象保存键值对，用数组保存有序元素，还可以表示字符串、数字、布尔值和 null。Zenodo 把本页命中放在嵌套的 `hits.hits` 数组中，一个标题字符串内部也可能有转义引号或换行。当前需求只展示文本，JDK 的正文处理器已经足够。将来若要逐条建立 Dataset，就需要识别对象层次、转义、字段类型及缺失值；那时可评估成熟的第三方 JSON 库。对一段字符串按逗号切分会把标题内部的逗号误当成字段边界。

**自己做一个改动。** 在 ZenodoClient 的 URI 构造处把 `size=5` 暂改为 `size=3`，按 README 重新编译并运行 ZenodoClientTest。服务端观察到的参数将与原断言不同。练习后恢复原值并重新编译测试。这项练习只用本地网络就能检出参数回归。真实互联网的记录、排序、限流和连通性都随时间变化，本地 HttpServer 可以精确制造 429、连接失败和未完成的正文。真实调用则能检验平台如今是否接受这组查询，以及命中记录确实属于哪种类型。

## V0.0.4 · 本地存储

## 跟着第二次保存走一遍

第一次执行 `--save-demo` 时，磁盘上还没有历史。程序在内存中构造三个 `Dataset`，把它们的六个字段写到文件，再退出。JVM 退出后，它分配的对象和目录都消失了。第二次启动时，`DatasetStore.load()` 读取文件，重新构造三个历史对象，随后将本轮的三个模拟对象依次交给同一目录。

以 DEMO-002 为例，这次构造的对象和从磁盘恢复的对象有各自的 Java 引用；用 `==` 比较引用会得到 `false`。研究目录关心的是“本地模拟目录中的 DEMO-002”。私有的 `record Identity(String source, String id)` 用两个字符串的值进行相等比较，空格和大小写也参与比较。两个对象生成相等的键后，`putIfAbsent` 找到旧值并保留它，这次添加返回 `false`。即使后来标题变了，展示的仍是最先加入的标题。

`HashSet` 可以判断一个键是否出现过。这里还需要保存首次对象和遍历次序，所以目录用一张 `LinkedHashMap` 同时保存键、值和插入顺序。读者取到的 `List.copyOf(datasets.values())` 是只读快照。两个分量独立比较，也避免了来源或 ID 本身含分隔符时拼接出相同字符串。

## 从字节恢复六个字段

`Path.of("data", "datasets.properties")` 表示相对当前工作目录的文件位置。创建 Path 只描述位置。`Files` 执行实际的建目录、打开文件、移动和删除。磁盘保存字节，Java 用字符串处理文本。保存时 `Writer` 把字符按指定的 UTF-8 编码写成字节，恢复时 `Reader` 用同一编码还原字符。“评”在 UTF-8 中占三个字节，磁盘字节数可能大于肉眼看到的字数。源码编译时的 `-encoding UTF-8` 与程序读写历史文件时使用的编码分别作用于两类文件。

每个属性的键和值都是字符串。下面是格式片段，省略了同一记录的其他字段。

~~~properties
count=1
dataset.0.id=007
dataset.0.title=\ 工程样本
dataset.0.description=第一行\n第二行
~~~

`count` 给出记录数，下标从 0 开始。字段名指明值的用途，所以文件中的行可以换序。`Properties.store(Writer, ...)` 负责转义需要保护的字符，例如值开头的空格、反斜杠、换行。`load(Reader)` 执行逆变换。上例标题以一个空格开头，描述读回后跨两行。UTF-8 解决字符如何映射为字节，Properties 转义解决字段内部的换行如何与属性之间的换行区分。日期用 ISO 文本往返，URI 用自身的字符串形式往返，百分号编码、查询和片段可以保留。

## 历史文件出错时会发生什么

打开文件遇到 `NoSuchFileException` 才考虑空历史。已存在的零字节文件缺少 `count`，会报格式错误。缺字段、坏日期、非法转义或重复属性也会终止读取。只有全部字段都通过检查，调用方才拿到目录。Java 的 `IOException` 是受检异常，存储方法用 `throws` 告知调用方这次操作可能失败，命令行入口统一打印诊断并以状态 1 退出。

保存时，两个进程若同时读到旧目录并各自写回，后写的一方可能丢掉另一方的新增记录。同目录的固定锁文件使本程序的写入者依次获得保存机会；遇到竞争的命令退出并提示重试。锁文件保留供后续进程打开，锁本身随通道关闭而释放。

拿到锁后，程序先读旧目录，再合并，最后写同目录临时文件。`try (Writer writer = ...)` 是 try-with-resources，正常完成或异常退出都会调用 `close()`。缓冲区里可能还有字节要写，因此只有关闭也成功后才执行 `Files.move` 原子替换。读者在路径上看到完整的旧文件或新文件。普通写入失败时清理临时文件。该机制依赖文件系统支持原子替换，突然断电后的持久性还受操作系统和硬件影响。

## 为什么 B 退出后还要让 C 试一次

A 和 B 是同一个 JVM 进程里的两个线程，各自有执行栈，但能访问同一个类的静态字段。通过 `java ... --save-demo` 启动的 C 则有自己的 JVM 和内存。如果 C 在 A 读取历史后加入三条记录，A 随后用旧快照原子替换文件，C 新增的记录就会消失。这叫丢失更新（Lost Update）。两份快照各自都可以是完整、合法的 Properties 文件。

早先的测试观察到 B 收到了锁冲突异常。问题发生在 B 处理异常并关闭通道时。部分系统会随通道关闭而释放本 JVM 在同一个文件上的其他锁。此时让 C 尝试保存，才能从另一进程检验 A 的文件锁是否仍有效。[Java 21 FileLock 平台说明](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/FileLock.html)

`new Semaphore(1)` 表示起初只有一份许可。`tryAcquire()` 把检查与领取作为一个不可分割的操作，有许可就领取，没有就立即返回 false。A 已领取时，B 会在接触锁文件通道前退出。C 在自己的 JVM 能领到自己的许可，仍需通过操作系统的文件锁。

保存方法用外层 `finally` 调用 `release()`，在内层锁与通道完成清理之后归还许可。读取损坏历史或写入失败也会走这条路径。领取失败的线程直接报告冲突，避免额外增加许可数。

并发测试用两个初值均为 1 的 `CountDownLatch` 约定先后顺序。计数减到 0 时，等待该闩锁的线程就能继续。A 开始取第一条模拟输入时，先用 `historyLoaded.countDown()` 告知测试线程历史已读完，再等待 `resume`。测试线程等到 B 调用结束、C 以状态 1 退出后，才用 `resume.countDown()` 恢复 A。最后重新启动 C 并核对四条磁盘记录。等待均设超时，用于暴露异常停滞；正常执行由信号推进。[并发回归测试](../src/test/java/researchradar/store/DatasetStoreLockTest.java)

## 为什么保存时检查符号链接

读取有效符号链接会打开目标文件。把同目录临时文件移动到链接路径时，被替换的却是目录中的链接。旧行为可能让目标保留旧内容、原链接名变成独立的新文件。保存者现在取得文件锁后，先用 `Files.isSymbolicLink(file)` 检查最终路径，再读取历史。这个检查也能识别指向缺失目标的链接。范围限于路径稳定且写入者遵守协议的普通本地存储。

## 动手观察首次记录保留

按 README 在临时目录保存一次；在练习副本的 `Main.createDemoCatalog()` 里只改 DEMO-002 的标题，重新编译后在**同一临时目录**再保存。你会看到重复 3、总数 3。`--list-saved` 展示最初的标题，无参数演示展示改后的标题。这个实验分别观察了内存样例和已落盘的历史，也说明把文件格式放在 `DatasetStore` 内可以让 `Dataset` 专心表达记录内容。

## V0.0.3 学习笔记（对应当时版本）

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
