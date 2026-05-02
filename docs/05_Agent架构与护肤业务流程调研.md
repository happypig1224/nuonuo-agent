# Agent 架构与护肤业务流程调研

调研日期：2026-11-30  
适用项目：小糯智肤（Nuonuo Skin AI）

本报告通过 302.AI 的 Exa 和 Bocha 检索，参考官方文档、公开仓库和产品页面。Perplexity 因额度不足未返回结果。开源案例用于分析公开架构，商业产品用于分析可观察的业务流程。调研未包含竞品实测或性能对比。

## 1. 多层记忆

| 对标项目 | 公开机制 | 对小糯的启发 |
| --- | --- | --- |
| Letta | Memory blocks 持续进入模型上下文。Archival memory 通过工具按需语义检索。 | 将近期回答普遍需要的护肤画像随请求装载。问到具体往事时再召回事件。 [Memory blocks](https://docs.letta.com/v1-sdk/memory/memory-blocks) · [Archival memory](https://docs.letta.com/v1-sdk/memory/archival-memory) |
| LangGraph | Checkpointer 管理单个 thread 的状态。Store 通过 namespace 组织跨 thread 数据。 | 按会话读取短期消息，按用户读取跨会话画像和事件。 [LangGraph Stores](https://docs.langchain.com/oss/python/langgraph/stores) |

小糯的设计把三个问题交给不同的数据层。

- **Redis 短期记忆**回答「刚才聊到哪里」。读取当前会话近期消息和摘要，用于解释「这瓶」「刚才那个方案」等指代。
- **MySQL 用户画像**回答「用户现在是什么情况」。保存肤质、护理目标和已知不耐受。发生冲突时，用户明确更正的信息应优先于自动提取。
- **Milvus 长期事件记忆**回答「过去什么时候发生过什么」。从有长期参考价值的对话中提取事件时间、产品或成分、事件摘要及观察结果，并关联来源消息。检索时先限定当前用户，再做语义召回，必要时用时间、产品或类型过滤。源记录被更正或删除时，需要同步处理派生索引。 [项目长期事件集合设计](03_系统架构与技术落地方案.md#44-milvus-24-向量集合规范-schema)

例如，「我是干敏肌」是画像。「上个月试用某款精华后泛红，两天后缓解」是历史事件。用户后来问「上次为什么停用那瓶精华」时，系统可以找回当时的记录，并把使用和泛红的先后顺序作为用户观察来转述。

## 2. 工具调用架构

Spring AI 的工具调用由应用执行。模型接收工具定义并返回调用请求，应用负责参数校验、执行函数和向模型回填结果。低层 ChatModel 由调用方编排，ChatClient 可以管理常见调用循环。MCP 提供跨进程的标准工具接口，适用于接入已有外部服务，或由多个客户端共享工具。 [Spring AI Tool Calling](https://docs.spring.io/spring-ai/reference/api/tools.html) · [ChatModel Tool Calling](https://docs.spring.io/spring-ai/reference/api/tools/chatmodel-tool-calling.html) · [Spring AI MCP](https://docs.spring.io/spring-ai/reference/api/mcp/mcp-overview.html)

| 能力 | 调用方式 | 应用控制 |
| --- | --- | --- |
| 成分配伍校验 | 涉及搭配时由后端固定执行 | 从图片提取并标准化成分后调用既有规则。图片不清楚时提示补图或核对标签。 |
| 查询历史护肤事件 | 只读工具，按意图或模型请求触发 | 从登录态注入用户身份。返回事件时间、摘要和来源标识。 |
| 查询具体产品成分 | 只读工具 | 输入品牌、产品及版本线索。返回成分、来源和待核对字段。 |
| 保存事件或修改画像 | 受控业务写入 | 按来源消息去重。高影响推断可进入待确认状态，保留更正和删除操作。 |

当前 Java 单体可先通过进程内工具验证链路。现有模型客户端主要解析文本增量。接入通用工具循环时需要支持工具定义、流式参数拼接、工具调用 ID 对应、结果回填、轮次上限和超时，并保留已有 SSE 卡片事件。 [模型客户端](../nuonuo-server/nuonuo-common/src/main/java/com/nuonuo/common/utils/LlmClient.java) · [对话编排](../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java)

## 3. RAG 架构

RAGFlow 强调复杂文档解析、面向检索的切分及答案引用。LangGraph 的 Agentic RAG 示例展示了按需检索、评估结果相关性及改写查询的流程。小糯可以在普通闲聊直接回应，在护肤机理、特定商品或历史经历等问题上走相应的取证路径。 [RAGFlow 文档](https://ragflow.io/docs/) · [RAGFlow 源码](https://github.com/infiniflow/ragflow) · [LangGraph Agentic RAG](https://docs.langchain.com/oss/python/langgraph/agentic-rag)

| 检索对象 | 检索方式 | 返回证据 |
| --- | --- | --- |
| 公共护肤知识 `skincare_knowledge` | 稠密向量覆盖口语表达，BM25 补足 INCI 名称、术语和缩写。融合后按需要重排。 | 原文段落、来源、章节、版本或日期。 |
| 个人事件 `user_episodic_memory` | 按用户过滤后做语义检索，结合时间和事件类型消歧。 | 事件摘要、发生时间、来源消息或明确的无匹配状态。 |
| 商品配方 | 先核对品牌、产品、地区和版本，再查询可追溯资料或读取用户提供的标签。 | 配方来源、适用版本和缺失字段。 |

项目文档的 Milvus 基线写为 2.4+。如果要使用 Milvus 直接将原始文本转换为稀疏表示的原生 BM25，应以 2.5 系列或经验证的更高版本为基线，并覆盖中文成分别名、英文 INCI、缩写和错拼。事件集合可以先评估语义向量加用户和时间过滤的召回表现。 [Milvus 2.5 原生全文检索](https://milvus.io/docs/v2.5.x/full-text-search.md) · [项目架构方案](03_系统架构与技术落地方案.md)

## 4. 相似业务流程

| 产品 | 公开流程 | 对小糯的启发 |
| --- | --- | --- |
| FeelinMySkin | 跟踪使用的产品，管理护肤例程。 | 将对话中形成的护理计划保存为可回看的例程，后续反馈关联原方案。 [FeelinMySkin](https://www.feelinmyskin.com/) |
| Miiskin | 跨时间记录照片、跟踪皮肤变化，并提供异步皮肤科服务。 | 保存照片日期、部位和拍摄条件。复查时呈现可比较的记录，并说明光线和角度造成的差异。 [Miiskin 影像记录实践](https://miiskin.com/about/news/twin-cities-dermatology-center-adopts-miiskin-pro/) |

对应小糯的业务链路可以分为四个动作。

1. **首次使用**。用户在对话中确认肤质、护理目标和已知不耐受，形成可编辑的 MySQL 画像。
2. **当次分析**。上传成分表或皮肤照片，提取可识别信息，按场景执行规则或检索公共资料，再给出有依据的回复。
3. **后续记录**。用户反馈使用、停用或皮肤变化，系统保存带时间、产品和来源的事件，并支持确认或更正。
4. **跨会话复查**。用户过一段时间以不同措辞问起历史经历，系统检索事件，结合当前画像和本轮输入继续对话。

## 5. 实现基线与验证

桌面检出的源码已核实 Redis 短期上下文和 MySQL 用户护肤画像接入对话。Milvus 事件写入与召回、公共知识 RAG 和通用工具循环仍需以端到端运行证据确认。现有配伍规则检查本轮文字，图片由模型处理。把视觉识别结果送入配伍规则是上述业务流程中待实现或验证的一环。 [当前对话编排](../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java) · [目标架构](03_系统架构与技术落地方案.md)

首条验证链可以从「记录一次护肤反应」开始，在新会话中改用不同措辞询问，验证召回结果与来源消息一致，并在更正或删除后再次查询。可分别测量事件字段提取准确率、Recall@K、来源引用正确率，以及更正后检索结果的一致性。
