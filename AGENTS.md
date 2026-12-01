# Research Radar 协作约定

## 项目目标和迭代节奏

Research Radar 服务于实证软件工程研究，也用于帮助项目作者通过真实代码学习完整的软件开发过程。优先交付可读、可维护、可亲自运行和验证的小版本。使用面向对象设计、演化式原型和迭代增量开发，由需求驱动技术选型。

每轮先确认用户本次授权的版本与验收范围。交付后停止，等用户体验并提出下一轮需求。多源发现、版本追踪、情报报告、LLM 分析、文献研究与探索性分析，以及云部署、开源发布均为远期目标。早期路线为 V0.0.1 单对象展示、V0.0.2 多对象管理、V0.0.3 关键词筛选、V0.0.4 本地持久化与去重、V0.0.5 Zenodo HTTP 原始响应、V0.1.0 视需求引入构建与解析工具形成检索闭环。路线可调整，列入路线不构成实现授权。

## 开发前与技术选型

- 检查当前目录、已有文件、Git 状态、Java 运行器与编译器的版本。保护用户文件和未提交修改。
- 初期使用 Java 21、JDK 标准库和兼容 Maven 惯例的源码目录。当前范围排除 Maven、Gradle、第三方 Java 依赖、Spring、数据库、Web 框架、Docker、AWS、LLM API、微服务和复杂设计模式。
- 新技术要对应已确认的真实需求，向用户说明引入的理由、解决的问题和现有代码所需调整。不得擅自安装软件。
- V0.0.1 仅使用标明模拟的数据，单对象展示；采集接口、过滤器、存储等需等待对应版本授权。

## 代码与中文注释

- 类名、方法名、变量名使用规范英文。类对应清楚的业务概念或单一职责，入口与核心逻辑分离，保持低耦合与高内聚。按需要运用封装、组合、接口、多态，遵循 KISS、YAGNI 和适度的 SOLID，优先选择容易解释和测试的实现。
- 所有手写源代码和测试代码必须有详细、准确的中文注释。文件头交代作用、模块、与其他文件的联系；类和接口使用中文 Javadoc 说明含义、存在理由、职责和适用的面向对象思想。
- 字段注释说明含义、保存目的，必要时解释类型选择。方法和构造方法使用中文 Javadoc 说明功能、原理、参数、返回值、适用异常，必要时说明设计动机。
- 在方法内解释重要的数据流、判断、循环或集合操作、相关 API 和初学者易误解之处。避免机械复述语法。测试注释说明目的、输入、预期与验证原理。
- 修改行为时同步修改实现、注释、测试和相应文档。

## 验证与教学交付

- 每次新增或修改功能都要新增或更新对应测试。初期用带独立入口的纯 Java 测试类，使用显式条件与 AssertionError。按功能覆盖正常、边界、异常和回归场景。
- 实际编译、运行主程序并执行测试，记录真实结果。若环境阻塞，说明具体原因并提供手动命令。不得虚构结果或为了通过测试而降低需求。
- 维护 README.md、AGENTS.md、CHANGELOG.md、docs/learning-notes.md 和 docs/architecture.md，只把已交付的功能记为完成。
- 每轮用中文说明功能与文件、类的职责联系、完整执行流程、Java 原理、面向对象设计和选型理由、实际测试及结果、编译运行与修改方法，以及当前局限。按初学者能跟上的顺序讲解。
- 使用明确版本号和变更记录，小范围提交，避免无关重构。未经明确授权，不推送、不公开、不修改远端，也不执行破坏性 Git 操作。提交前审阅实际文件清单，排除 API Key、个人配置、私人科研数据和运行时数据。

<!-- BEGIN RESEARCH SKILL ROUTING v1 -->
## Research Skill Routing

- 处理计算机科学、软件工程科研任务时，按用户当前要完成的工作选择已安装 Skill。用户显式指定优先；否则先选最具体的专业 Skill，仅在任务跨阶段时组合互补 Skill。不要一次读取全部 Skills，也不要仅因出现“论文”“数据”就启动完整科研流程。
- 先确认实际名称、路径和调用策略，再读取选中 Skill 的 SKILL.md；只读取当前任务所需的 references。简短说明采用了哪个 Skill。目录存在、已读取、已执行步骤、已验收完成是不同状态，不得用自述替代工具记录。
- 优先用当前环境提供的目录。若短列表没有某个下列 Skill，只检查其在 ~/.codex/skills/<name>/SKILL.md 或 ~/.agents/skills/<name>/SKILL.md 的确切路径及 agents/openai.yaml；尊重禁用和 allow_implicit_invocation 策略。缺失时说明，不杜撰别名，不安装或修改已有 Skill。
- 同名技能优先采用当前项目版本，记录准确路径；涉及特定框架、领域或投稿场所时，优先用对应专用 Skill。
- 若任务比上述路由更专业且当前短列表无合适候选，可按主题定向检索已安装 Skill 的名称和 description；先选候选，再读取正文，避免批量加载全库。

| 当前工作 | 优先路由（仅在已安装且可用时） |
| --- | --- |
| 科研选题、可行性与可检验假设 | research-ideation；需要从已有文献找空白时 research-gap-finder |
| 检索论文、综述 | find-papers / literature-review，按检索或综合任务选择 |
| 基于给定文献识别研究空白 | research-gap-finder；新颖性核验按需加 novelty-assessment |
| 实验之前设计对照、随机化、重复与消融 | experimental-design；CS/ML 论文证据链与消融方案可选 ccf-experiment-designer |
| 已采集数据的检验、效应量与不确定性 | statistical-analysis；样本量规划 statistical-power |
| 科研图、图表布局、架构图设计或制作 | ccf-visual-composer；遵守其必要前置技能，数值图优先数据驱动 |
| 论文写作 | systems-paper-writing / ml-paper-writing / scientific-writing，按领域选一个主技能 |
| 论文方法与贡献评审 | academic-paper-review / ccf-paper-reviewer；仅核对结论与证据时 verify-claims |
| 文中数字、显著性、SOTA 等主张审计 | verify-claims；引用真实性与元数据另用 verify-citations |
| BibTeX、DOI、作者年份与来源真实性核验 | verify-citations；语义支持性与文献真实性分开报告 |
| 投稿前检查 | preflight-check / ccf-submission-checker，按目标 venue 加对应专用技能 |

- 当前安装名是 experimental-design 和 academic-paper-review；experiment-design、research-paper-review 不视为已安装别名。
- 简单翻译、普通算术、常规代码修复或一句文字改写，不因科研关键词自动加载科研流程；除非用户明确要求使用某 Skill。
- 先核对执行环境、依赖与输入证据。缺包、权限或联网条件不足时报告具体限制；不得为完成 Skill 擅自安装依赖、启动付费计算、修改论文/数据、对外发送或发布。用户本轮已有授权仍有效。
<!-- END RESEARCH SKILL ROUTING v1 -->
