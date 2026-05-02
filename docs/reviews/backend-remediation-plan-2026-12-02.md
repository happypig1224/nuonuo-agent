# 后端 P1、P2 修复计划

2026-12-02 · 方案草案 · 审查基线 `ed74e8f` · 9 项 P1，14 项 P2

编号与原审查报告一致。下文的测试均为实施阶段要编写的用例，验收条件均为预期行为。基线的 21 个测试是上一轮执行结果。负责人按模块职责建议分配。[原审查报告](backend-code-review-2026-12-02.md)

## 开发与验收方式

本文将 SDD 定义为规格驱动开发（Specification-Driven Development）。每项先确定调用方可观察的行为、数据归属、失败语义及兼容边界，再使用 TDD 的 Red → Green → Refactor 验证这些约束。团队可直接把每个编号作为修复任务和测试报告的关联号。

| 阶段 | 实施者要留下的证据 |
|---|---|
| 规格 | 在对应编号下确认入口、输入、前置状态、成功及失败结果，涉及接口时给出新旧请求、响应或 SSE 事件样例。规则阈值、额度等外部决定记录来源和版本。 |
| Red | 先加入会揭示现有缺陷的测试，在基线上运行并保存实际值与期望值。失败原因须指向该缺陷。对必须保留的旧行为，先加通过的兼容测试。 |
| Green | 按建议边界完成最小修改，运行同一用例。涉及事务、唯一键、锁、TTL、Servlet 派发或文件下载时，测试必须经过对应真实组件。 |
| Refactor | 在测试通过后整理职责与重复逻辑，复跑受影响模块、跨模块消费者及项目既有测试。不得把成功条件降为只检查方法调用次数。 |
| 验收 | 每项附红绿记录、环境及依赖版本、外部可观察结果、持久状态和负例。数据库迁移附空库、旧库升级、重复执行回填和兼容版本回退的证据。 |

工程采用 Java 17、Spring Boot 3.3.5 和项目现有模块边界。跨模块用 Service 契约，数据写入由所属模块承担。新增模型使用项目要求的 POJO，入参使用 Jakarta Validation，接口沿用统一异常和 Result 映射；SSE 已建立后按事件协议报告失败。异步任务有明确执行器、容量、失败归属和上下文生命周期。依据为项目手册 §2.2、§3.6–3.11、§4–7，以及阿里手册 PDF 第 15 页的线程资源规约和第 26 页的用户权限规约。[项目 Java 手册](../architecture/java-development-handbook.md) · [阿里巴巴 Java 开发规范手册](<../architecture/阿里巴巴Java开发规范手册(终极版).pdf>) · [成分防御架构 §5.4](../03_系统架构与技术落地方案.md)

## 实施顺序与依赖

优先降低线上准入风险。下表是可独立评审的变更组；同一行中用箭头标明必须先确定的契约。与 P1 共用状态或数据模型的 P2 随组交付。

| 变更组 | 建议实施次序 | 集成验收点 |
|---|---|---|
| 护肤安全 | 01、02 → 07；21 依赖已核准规则，22 复用同一检查 ID | 从聊天、直接检查两个入口覆盖确定命中、未知及不可用；L3 可见建议与 L4 审计结果可区分。 |
| 身份与部署 | 03、16；19 → 05、06；18 单独灰度 | 两设备和线程复用通过；真实模板可部署；登录兼容旧散列。 |
| 用户记忆 | 先确定 09 的事实键，与 14、15 一起迁移 | 单句多事实、旧墓碑、并发删除用同一组数据库夹具回归。 |
| 聊天完成语义 | 12 → 13；17 接入模型、转写和调度入口 | 真实消费者能区分取消、失败和完成。观察到 done 的轮次立即可读。 |
| 归档与下载 | 04、08 → 10；11 的日志脱敏可先交付，签发与 20 复用 04 | 手动导出、定时归档及本地下载读取同一版本。大于 100 条的快照还原完整。 |
| 告警 | 23 可独立交付；22 的积压告警接入后再联合演练 | 内部失败指标可独立采集，渠道恢复后能再次发送。 |

两处客户端契约已核对。历史调用读取 Result 中的数组，流式消费者会把没有 done 的 EOF 也交给成功回调。08 应安排分页消费者迁移，12、13 联调时检查旧端和新端对终态的处理。[现有历史请求](../../nuonuo-h5/src/services/chatService.ts#L35) · [现有 SSE 消费者](../../nuonuo-h5/src/services/chatService.ts#L172)

## 逐项规格与 TDD 计划

### 01 · P1 · 命中禁忌时由规则决定最终回复

牵头与协作模块：ingredient、chat。现有入口：[ChatServiceImpl.java L281](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L281)、[IngredientCheckServiceImpl.java L159](../../nuonuo-server/nuonuo-ingredient/src/main/java/com/nuonuo/ingredient/service/impl/IngredientCheckServiceImpl.java#L159)。

- **规格**　同一轮卡片、正文与历史使用同一份规则判定。严格禁用由服务端直接输出核准结论；多个命中项按严重度及稳定次序展示，低级别结果不能掩盖禁用项。
- **Red**　串联真实判定器、种子规则和聊天编排，只替换外部依赖。构造单体禁用和类别提醒同时命中，捕获 SSE 全序列与最终文本。旧版只展示第一项，模型入参缺少禁用依据。
- **Green / Refactor**　复用现有 ConflictDetail 形成不可变的判定快照；硬拦截分支在调用模型、RAG、生成流程卡之前结束。需生成说明的谨慎分支只传受控规则上下文，安全意见由模板输出。保留 warning_card 旧字段，新增明细，并在旧端可读的正文列全命中结论。
- **验收**　覆盖严格、谨慎、无命中以及词典加载顺序变化；硬拦截模型调用数为 0，各出口严重度与建议一致。严重皮损样例的固定回复包含“请前往正规医院皮肤科面诊”。

### 02 · P1 · 区分无冲突与检查不可用

牵头与协作模块：ingredient、chat。现有入口：[ChatServiceImpl.java L249](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L249)、[ChatServiceImpl.java L105](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L105)。

- **规格**　直接检查接口返回明确的服务不可用状态；聊天遇到无法完成的配伍核查，返回保守回复，停止配伍推荐。空规则快照和合法的零命中具有不同语义。
- **Red**　分别注入规则读取异常、首次快照未就绪、有效快照零命中，比较 HTTP、SSE、模型调用次数和错误计数。旧版异常返回 null 后进入 NORMAL 分支。
- **Green / Refactor**　规则快照标记版本与就绪状态；内部检查显式区分命中、未命中、不可用。直接接口复用统一 Result/异常映射并声明 503；SSE 已建立后按约定发送可读提示或 error。无法可靠判断是否涉及配伍时走保守分支。
- **验收**　故障轮不输出搭配或流程卡，普通合法零命中的流程可继续。服务恢复后下一轮重新检查，严重皮损提示在降级路径仍可达。

### 03 · P1 · 注销生效后撤销所有设备的账号访问

牵头与协作模块：user、bootstrap。现有入口：[UserServiceImpl.java L120](../../nuonuo-server/nuonuo-user/src/main/java/com/nuonuo/user/service/impl/UserServiceImpl.java#L120)、[AuthInterceptor.java L51](../../nuonuo-server/nuonuo-bootstrap/src/main/java/com/nuonuo/bootstrap/interceptor/AuthInterceptor.java#L51)。

- **规格**　注销事务提交后开始的新授权检查必须拒绝该账号全部令牌。普通登出只撤销本设备。明确已开始的 SSE 边界，停止注销后才启动的付费步骤或新写入。
- **Red**　用 MySQL 8.4、Redis 和两台模拟设备登录同一账号。设备 A 注销后，设备 B 分别读历史、改记忆、发聊天。为注销提交与缓存清理设置屏障，覆盖缓存清理失败、并发登录、单设备登出。
- **Green / Refactor**　由 user 暴露最小账号有效性查询；先以数据库账号状态作为授权事实源，拦截器通过服务接口校验旧、新令牌。注销逻辑删除生效后清理关联会话，清理可重试；登录签发及在途写入按账号生命周期复核。数据库不可读时拒绝敏感请求。
- **验收**　旧令牌在 Redis 仍存在时新请求也返回 401/A0401；其他账号继续使用，普通登出保留同账号另一设备。回退版本必须保留账号状态检查。

### 04 · P1 · 归档键隔离用户、会话和版本

牵头与协作模块：media、chat。现有入口：[MediaAssetServiceImpl.java L84](../../nuonuo-server/nuonuo-media/src/main/java/com/nuonuo/media/service/impl/MediaAssetServiceImpl.java#L84)、[MediaAssetServiceImpl.java L139](../../nuonuo-server/nuonuo-media/src/main/java/com/nuonuo/media/service/impl/MediaAssetServiceImpl.java#L139)。

- **规格**　每个已发布归档绑定唯一拥有者、会话和不可变版本。同一归档的重试引用同一版本；重新生成新版本不改变旧链接所读字节。
- **Red**　构造会被旧规范化规则合并的两组合法标识，在隔离存储中创建不同内容。验收键、元数据、先前签发链接的内容摘要和越权拒绝；加入两实例同时创建同一版本。
- **Green / Refactor**　由 media 分配不可变归档 ID 并生成对象键，以归属和版本唯一约束发布元数据；chat 只传经授权的归档快照。对于来源有歧义的旧对象，停止签发，从用户范围内的源消息重建；归属可证的历史对象走受控迁移。
- **验收**　两个用户与两个会话各自只读到本版本；并发重放仅一个已发布版本。已发出的旧签名链接按实际存储策略隔离或等待失效，期间不再覆盖旧键。

### 05 · P1 · 部署默认隔离 Redis 会话数据

牵头与协作模块：平台、bootstrap。现有入口：[docker-compose.yml L25](../../deploy/docker-compose.yml#L25)、[AuthInterceptor.java L51](../../nuonuo-server/nuonuo-bootstrap/src/main/java/com/nuonuo/bootstrap/interceptor/AuthInterceptor.java#L51)。

- **规格**　部署 Compose 的 Redis 只对专用网络提供服务。应用与健康检查使用配置的认证身份，凭据不进入日志、镜像或 CI 产物。
- **Red**　对仓库部署模板做结构断言，检查宿主机发布端口、认证配置及 secret 挂载；在隔离 Compose 内验证有凭据的应用能读写自己的测试键，缺失凭据不能读取。
- **Green / Refactor**　移除默认宿主机端口发布，以 Redis ACL 或受控密码文件配置认证，与应用的 Spring 属性对应。为已有卷和运行中客户端设计凭据轮换顺序，健康检查使用适当权限。
- **验收**　仓库实际部署入口可启动，Redis 无默认宿主机发布，错误凭据请求被拒，重启后认证有效。证据只保留脱敏配置与测试结果。

### 06 · P1 · 交付可启动的部署模板

牵头与协作模块：平台、bootstrap。现有入口：[docker-compose.yml L47](../../deploy/docker-compose.yml#L47)、[.env.example L2](../../deploy/.env.example#L2)。

- **规格**　使用示例生成部署环境后，Flyway、数据源、Redis 和模型能力按声明配置。容器地址使用服务名，缺少必要配置在启动时明确失败，模型可选性与 07 一致。
- **Red**　在一次性 Compose 项目用全新卷和既有结构卷分别启动。先验证最终 profile、jdbc 地址、Redis 地址及虚拟模型配置的绑定，再验 Flyway、健康检查和注册登录。旧模板把应用指向本容器。
- **Green / Refactor**　在实际 Makefile 所用 Compose 中显式选择 prod，映射 MYSQL_*、Redis 凭据和示例模型配置到后端已读取的属性，补齐必要服务健康检查。保留直接本地开发配置。
- **验收**　样例所需的占位凭据在测试环境可替换，空库建表、旧库升级、应用重启后登录均成功。普通聊天可在参考资料服务离线时工作；线上绝不将完整解析配置写进日志。

### 07 · P1 · 限定知识检索故障对聊天的影响

牵头与协作模块：chat、ingredient。现有入口：[ChatServiceImpl.java L297](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L297)、[ChatServiceImpl.java L122](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L122)。

- **规格**　普通对话允许没有参考资料；需要依据的专业回答在资料不可用时说明限制。无模型密钥时不启动依赖该密钥的检索。确定性禁忌先执行。
- **Red**　测试普通聊天、需依据的问题、严重症状、无模型密钥四条路径；分别模拟 embedding 超时、Milvus 集合缺失和合法空结果。记录外部调用次数和用户实际收到的事件。
- **Green / Refactor**　把是否需要资料、依赖是否可用、是否有命中分开；优先检查能力配置。为检索设置小于整轮预算的截止时间，依赖故障按用例降级，不向模型注入虚构引文。
- **验收**　普通对话继续，无密钥分支的 embedding 调用为 0；需依据的回答不声称已查到资料。规则拦截与严重症状转诊在资料离线时仍通过。

### 08 · P1 · 稳定分页并完整导出会话

牵头与协作模块：chat、media。现有入口：[ChatServiceImpl.java L80](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L80)、[ChatArchiveJob.java L64](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/job/ChatArchiveJob.java#L64)。

- **规格**　历史保留现有 Result 内数组；新增兼容分页查询或独立分页入口，向调用方提供下一页游标。导出按归属读取同一快照全部消息，有界占用内存。
- **Red**　在真实 MySQL 写入 0、100、101、205 条消息及同秒消息。跨页并发新增一轮，比较导出清单与独立快照查询的有序 ID；覆盖旧 H5 读取、非法游标和另一用户游标。
- **Green / Refactor**　以 (gmt_create,id) 为稳定顺序，游标绑定用户、会话及排序边界，按执行计划补索引。导出可在一致性读内分块生成临时文件并核对计数/摘要，结束数据库事务后上传；大导出设置磁盘预算与清理。H5 逐页消费新契约。
- **验收**　205 条全部进入归档，无重复、漏项或越权；快照后提交的行只出现在后续导出。新端能翻到最后一条，旧端数组仍可解析。

### 09 · P1 · 按独立事实保存过敏和不耐受

牵头与协作模块：memory、chat。现有入口：[MemoryServiceImpl.java L112](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L112)、[MemoryServiceImpl.java L140](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L140)。

- **规格**　同一用户可同时保存多个明确自述的过敏或不耐受事实。表述含糊、否认、转述不得自动新增事实，也不能静默清除用户手动记录。
- **Red**　用同句及分次陈述两项的样例，通过提取、MySQL 落库、档案列表及下一轮上下文逐层断言。加入否定、同义词、重复输入、旧 INTOLERANCE 行、人工删除案例。
- **Green / Refactor**　使用受控成分标识及事实类型作为稳定业务键，作用于现有用户范围；收集全部明确项。可判定的老行转换为独立键并保留来源，模糊行保留原文供用户确认。与 14、15 共用墓碑及版本规则。
- **验收**　两项都可见，改删一项不改变另一项。迁移重跑不重复；新老库比较时逐用户核对有效项和墓碑。此前已被覆盖的内容仅在有可信来源时恢复。

### 10 · P2 · 跨批次领取并幂等发布归档

牵头与协作模块：chat、media。现有入口：[ChatMessageMapper.java L19](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/mapper/ChatMessageMapper.java#L19)、[ChatArchiveJob.java L66](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/job/ChatArchiveJob.java#L66)。

- **规格**　同一会话内容版本最多发布一次，已完成版本退出待处理集合；任务中断可继续，晚到消息可形成下一版本。
- **Red**　准备 101 个过期会话，让两个 worker 竞争同一批次；分别在领取后、上传后、登记前停止一个实例。重复运行并检查最后一个会话、可见版本数和遗留对象。
- **Green / Refactor**　chat 维护任务状态、内容版本、带到期时间的领取租约与代次；采用短事务条件领取，事务外上传，按租约代次与版本确认。复用 04 对象标识、08 快照及已有会话元数据；对只有消息没有会话行的历史数据先补索引或任务。
- **验收**　最终覆盖全部 101 个会话，每个版本一份已发布元数据，过期 worker 无法覆盖新结果。监控最老未处理时间、失败次数与孤儿清理结果。

### 11 · P2 · 私有下载链接按需签发

牵头与协作模块：media、chat。现有入口：[ChatArchiveJob.java L67](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/job/ChatArchiveJob.java#L67)、[MediaAssetServiceImpl.java L101](../../nuonuo-server/nuonuo-media/src/main/java/com/nuonuo/media/service/impl/MediaAssetServiceImpl.java#L101)。

- **规格**　存储稳定对象键和归属。仅在下载授权通过后签发短期 URL；日志、异常和持久化行不包含签名凭据。
- **Red**　用短 TTL、可控时钟与测试签名标记验证首次签发、过期重签、归属变化、错误分支；检查捕获的应用日志和数据库。旧版归档成功日志和 storage_url 均含标记。
- **Green / Refactor**　分离上传登记与签发，定时归档仅记录归档 ID、条数及结果。旧元数据只在受信任桶、已核实归属和对象存在的条件下提取键；失败转 04 重建。既有 GET 返回字段由兼容适配保留，新写入通过显式创建动作。
- **验收**　到期可重签同一内容，未授权不返回地址，测试标记在日志及新增持久行中出现 0 次。历史日志按既定留存和授权策略处置。

### 12 · P2 · 可见输出后的中断只有一个终态

牵头与协作模块：common、chat；H5 联调。现有入口：[LlmClient.java L154](../../nuonuo-server/nuonuo-common/src/main/java/com/nuonuo/common/utils/LlmClient.java#L154)、[LlmClient.java L127](../../nuonuo-server/nuonuo-common/src/main/java/com/nuonuo/common/utils/LlmClient.java#L127)。

- **规格**　首次可见回答片段之前，可在整轮预算内重试可恢复的上游故障；首次写出尝试起即禁止重播模型内容。done、error、用户取消互斥。
- **Red**　用本地 HTTP 流替身在响应前、首段后注入失败，覆盖解析异常、客户端断开、缺少结束标记和备用模型。记录调用次数、帧序列与消费者终态。H5 另测 error 后 EOF 和无终止帧 EOF。
- **Green / Refactor**　把首段写出状态放在主备模型共享的调用状态中，区分上游可恢复错误和下游写失败，统一取消订阅、关闭响应体。修正 H5 把任意 EOF 解释为成功的逻辑。重试请求是否产生供应商费用取决于供应商幂等能力。
- **验收**　首段后模型尝试数为 1，已有文本不重播；无完成标记不显示成功，取消后停止读取。旧客户端联调通过后再依赖新的终态语义。

### 13 · P2 · 持久化成功后再确认聊天完成

牵头与协作模块：chat、bootstrap。现有入口：[ChatServiceImpl.java L157](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L157)、[ChatServiceImpl.java L161](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L161)。

- **规格**　done 表示该轮消息已提交且能从主库按用户和会话读取；正常模型、保守模板和无密钥回复使用同一完成协议。
- **Red**　在第二条消息写入前注入故障，在事务提交后、发送 done 前模拟断连；重复同一请求 ID，检查模型调用次数、物理行、即时历史和客户端终态。
- **Green / Refactor**　使用客户端可选请求 ID；新客户端首次请求生成并在重试复用，旧客户端每次接收服务端轮次 ID。以用户、会话、请求 ID 唯一领取，重复请求核对内容；同一事务写完整消息对并标记已完成，事务外发 done。索引和短期记忆按已提交轮次去重。
- **验收**　事务失败时两行都不提交并返回 error；同键同载荷已完成重试读取原结果，不同载荷返回冲突。旧请求缺少稳定键时仅保证单次请求内原子性。

### 14 · P2 · 墓碑只抑制对应事实的自动提取

牵头与协作模块：memory。现有入口：[MemoryServiceImpl.java L136](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L136)、[MemoryServiceImpl.java L153](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L153)。

- **规格**　人工删除的事实保留墓碑。后续同轮提取遇到墓碑时跳过该项，其他合法事实继续提交。
- **Red**　在 MySQL 8.4 删除一条记忆，再输入该键和一个新键，分别查物理行、墓碑版本、新有效行及 memory_extracted 事件。重复这一轮应稳定。
- **Green / Refactor**　按用户与事实键读取当前有效版本或墓碑，明确跳过结果；合法竞争按唯一键重新读取。数据库不可用等真实故障照常传播，事件只反映已提交的新变化。
- **验收**　原键保持删除状态，无新 ACTIVE 版本；另一个键只增加一次。批量清空后的重复提取同样适用。

### 15 · P2 · 并发提取遵守人工删除和修改

牵头与协作模块：memory。现有入口：[MemoryServiceImpl.java L142](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L142)、[MemoryServiceImpl.java L73](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L73)。

- **规格**　状态转换由拥有者、目标 ID、旧状态与期望版本共同约束。人工删除优先，自动提取也不能基于旧快照覆盖用户刚作的更正。
- **Red**　两个独立 MySQL 事务用屏障控制顺序。提取先读，人工删除或更正先提交，再放行提取；反向顺序也执行。检查影响行数、版本、最终值与事件。
- **Green / Refactor**　把整实体 updateById 改为精确字段条件更新；手动修改、单删和清空均维护版本或等价冲突标识。零行时重读，遇墓碑或手动修改结束该项。
- **验收**　两个提交顺序均不复活墓碑，不覆盖手动修改；同一键并发首建最多一个有效事实。保留有界重试和冲突计数。

### 16 · P2 · 在同步及异步 Servlet 线程出口清理身份

牵头与协作模块：bootstrap、chat。现有入口：[AuthInterceptor.java L55](../../nuonuo-server/nuonuo-bootstrap/src/main/java/com/nuonuo/bootstrap/interceptor/AuthInterceptor.java#L55)、[AuthInterceptor.java L60](../../nuonuo-server/nuonuo-bootstrap/src/main/java/com/nuonuo/bootstrap/interceptor/AuthInterceptor.java#L60)。

- **规格**　UserContext、MDC 在每次请求派发进入与退出时成对绑定和清理。工作线程只获得当前任务所需的受控快照。
- **Red**　用嵌入式 Servlet 容器及受限线程数强制线程复用。连续执行 SSE、认证失败、公开入口、另一用户请求，并覆盖异步重派发、超时、异常终止。测试日志采集器记录测试线程身份。
- **Green / Refactor**　拦截器增加 afterConcurrentHandlingStarted 清理，保留 afterCompletion；认证未通过和 preHandle 抛错时也清理。审查装饰执行器在调用线程执行时恢复外层上下文的行为。
- **验收**　复用线程时公开请求无残留用户，后续请求与日志属于各自 trace；任务完结线程上下文为空或恢复既有外层值。

### 17 · P2 · 隔离阻塞任务并控制付费入口

牵头与协作模块：bootstrap、chat、media、ingredient。现有入口：[ChatServiceImpl.java L101](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L101)、[MediaAssetServiceImpl.java L53](../../nuonuo-server/nuonuo-media/src/main/java/com/nuonuo/media/service/impl/MediaAssetServiceImpl.java#L53)。

- **规格**　模型、媒体和后台任务各有已知并发上限与有限队列。聊天和转写在付费操作之前执行用户和全局准入；过载时明确拒绝或延后。
- **Red**　用慢上游和屏障占满小容量测试池，多用户、两实例同测。超过测试配额的请求返回 429 且供应商调用数不增加；断连、超时、队列满与配额存储故障均有断言。
- **Green / Refactor**　沿用现有执行器配置方式，按阻塞类型分配有界执行器并显式注入；避免将堵塞任务退回 Servlet 线程。通过 Redis 原子领取带 TTL 的并发名额，按请求预留再结算成本。后台审计积压走 22 的持久队列。
- **验收**　慢模型不耗尽媒体或审计执行容量，名额异常退出后可回收。生产值由实例 CPU、数据库连接、供应商预算和压测分位数确定，记录拒绝率、成本和积压。

### 18 · P2 · 升级密码成本并兼容存量散列

牵头与协作模块：user、bootstrap。现有入口：[UserServiceImpl.java L40](../../nuonuo-server/nuonuo-user/src/main/java/com/nuonuo/user/service/impl/UserServiceImpl.java#L40)、[UserServiceImpl.java L155](../../nuonuo-server/nuonuo-user/src/main/java/com/nuonuo/user/service/impl/UserServiceImpl.java#L155)。

- **规格**　旧 PBKDF2-HMAC-SHA256 10,000 次格式能登录；新建及成功升级的账号保存算法、工作因子、盐和散列。验证失败不得改写凭据。
- **Red**　使用合成旧、新凭据及损坏格式，覆盖正确密码、错误密码、并发登录、修改密码与重哈希竞争。测试现有 password_hash VARCHAR(128) 的实际容量。
- **Green / Refactor**　沿用 PBKDF2-HMAC-SHA256，以 OWASP 600,000 次为新格式基线，在目标实例压测；先全量发布能读两种格式的版本，再启用新写。用原散列作为条件原子升级，并限定可接受算法与工作因子。结合登录节流和计算并发上限。
- **验收**　升级后新旧账号均可登录，改密不被并发重哈希覆盖。需要扩列时先做兼容迁移。停止新写后可回到双读版本；已升级散列不能还原成旧格式。

### 19 · P2 · 限制 Docker 构建上下文

牵头与协作模块：平台。现有入口：[docker-compose.yml L38](../../deploy/docker-compose.yml#L38)、[Dockerfile L12](../../deploy/Dockerfile#L12)。

- **规格**　仓库实际 Makefile/Compose 构建入口只接收所需源文件与构建描述。环境文件、上传、日志、构建产物均排除在传送范围之外。
- **Red**　在一次性测试上下文各层放无敏感标记，使用与实际 Dockerfile 相同的忽略规则检查上下文和 builder 阶段。另设一个必需源码标记作为正对照，并构建最终镜像。
- **Green / Refactor**　在实际上下文根设置 .dockerignore，或采用与 deploy/Dockerfile 匹配的 Dockerfile.dockerignore；按需缩小 COPY 范围，并覆盖嵌套环境文件。
- **验收**　排除项在测试上下文、builder 文件系统中均未出现，必需项存在且构建成功。既有远程缓存的访问记录由平台另行核实，验收结论限定于新构建。

### 20 · P2 · 提供经过归属校验的本地归档下载

牵头与协作模块：media、chat；H5 联调。现有入口：[MediaAssetServiceImpl.java L109](../../nuonuo-server/nuonuo-media/src/main/java/com/nuonuo/media/service/impl/MediaAssetServiceImpl.java#L109)、[MediaAssetServiceImplTest.java L61](../../nuonuo-server/nuonuo-media/src/test/java/com/nuonuo/media/service/impl/MediaAssetServiceImplTest.java#L61)。

- **规格**　本地与 OSS 返回的地址均可由合法用户实际下载。通过归档 ID 解析文件，不把 uploads 目录整体公开。
- **Red**　启动 HTTP 测试服务并用临时目录写入归档。实际下载，核对字节和内容类型；使用另一测试账号、缺失元数据、丢失文件和越界元数据，检查统一拒绝或缺失语义。
- **Green / Refactor**　本地下载路由复用 04 的归属与 11 的签发策略；校验真实路径属于存储根目录并处理符号链接。H5 如需 Bearer，则使用认证请求下载 Blob。生产要求 OSS 的环境在启动时显式检查。
- **验收**　授权下载的摘要与归档一致，匿名和其他用户不能取文件，错误响应不含本机路径。重复获取可读地址不生成新的逻辑归档。

### 21 · P2 · 用已核准的 pH 条件执行第二层规则

牵头与协作模块：ingredient；规则负责人复核。现有入口：[IngredientCheckServiceImpl.java L142](../../nuonuo-server/nuonuo-ingredient/src/main/java/com/nuonuo/ingredient/service/impl/IngredientCheckServiceImpl.java#L142)、[V20261127_01__init_schema.sql L46](../../nuonuo-server/nuonuo-bootstrap/src/main/resources/db/migration/V20261127_01__init_schema.sql#L46)。

- **规格**　单体优先，其后评估类别规则及经审核的 pH 条件。明确数据来源、区间端点和未知值行为。字典适宜区间不能充当产品实际测量值。
- **Red**　由规则负责人提供含类别、数据含义、区间边界和期望结果的版本化样例。先用合成条件测试边界内外、空区间、单位错误、L1 命中、旧类别规则和多组分。
- **Green / Refactor**　将核准条件作为可版本化规则数据，保留既有类别判定；缺少必要数据标记不确定，进入保守提示和审计。上线前在脱敏样例中对比旧新判定差异。
- **验收**　每项改变都有规则版本和可追踪依据，未知值不自动判安全，向量检索不能改写 L1/L2。未经业务核准的阈值保持停用。

### 22 · P2 · 让未收录组合的审计可恢复投递

牵头与协作模块：ingredient、chat。现有入口：[IngredientCheckServiceImpl.java L184](../../nuonuo-server/nuonuo-ingredient/src/main/java/com/nuonuo/ingredient/service/impl/IngredientCheckServiceImpl.java#L184)、[IngredientCheckServiceImpl.java L195](../../nuonuo-server/nuonuo-ingredient/src/main/java/com/nuonuo/ingredient/service/impl/IngredientCheckServiceImpl.java#L195)。

- **规格**　触发 L3 后先保留安全建议，同时为 L4 建立持久责任。重试同一次检查只生成一条审计，独立多次真实检查可分别计数。
- **Red**　覆盖两个入口：聊天和直接成分检查。注入目标表临时失败、写待办后进程终止、消费提交后确认前终止；以同一事件 ID 重放，检查待办和最终审计行。
- **Green / Refactor**　在成分模块的短事务内登记耐久待办，事件键包含来源及稳定检查 ID。消费者异步幂等写审计、退避、超限转人工重放。整个 MySQL 不可写且没有其他耐久介质时，返回保守提示并明确检查未完整完成，不宣称已受理；用独立指标告警。
- **验收**　恢复后每个已受理检查收敛到一条审计，积压可查、可重放；失败期没有普通搭配建议。测试覆盖线程饱和以及第 13 项的同轮重复请求。

### 23 · P2 · Webhook 确认成功后才进入冷却

牵头与协作模块：common、平台。现有入口：[WebhookAlertNotificationService.java L55](../../nuonuo-server/nuonuo-common/src/main/java/com/nuonuo/common/alert/WebhookAlertNotificationService.java#L55)、[WebhookAlertNotificationService.java L82](../../nuonuo-server/nuonuo-common/src/main/java/com/nuonuo/common/alert/WebhookAlertNotificationService.java#L82)。

- **规格**　同一告警发送中合并重复请求；确认成功才开始冷却。超时、非成功 HTTP 或渠道明示失败，均保留有界重试机会。
- **Red**　用可控 Clock 和本地 HTTP 替身，依次返回超时、限流、服务端错误、成功；并发触发同键，跨过冷却边界。记录尝试数、响应确认和下一次可发送时间。
- **Green / Refactor**　消费 sendAsync 的完成结果，验证 HTTP 与渠道约定的成功体；按键维护原子在途状态，失败退避，过期释放。按实际部署说明实例内去重范围；需要跨实例合并时再使用共享协调，故障指标独立于该 Webhook。
- **验收**　最初失败不会吞掉下一次有效告警；成功后冷却生效，重试有上限。对端已收到而响应丢失时允许有限重复，有渠道幂等键则复用。

## 数据迁移、灰度与回退

| 数据或配置 | 切换次序 | 暂停或回退条件 |
|---|---|---|
| 用户会话与密码 | 先上线有效账号校验和双格式读取，再启用新散列写入。用保留旧令牌与旧散列的测试账户观察。 | 发现已注销身份仍可访问时停止放量。保留失效校验。认证错误率异常时停重哈希并回退到双读版本。 |
| 记忆与墓碑 | 用新 Flyway 版本新增兼容字段或索引，分批回填，按用户核对有效事实、人工修改和墓碑。混部期间先升级读写兼容能力，再启用多项写入，避免旧节点继续按单键覆盖。 | 发现重复有效键、墓碑复活或人工更正丢失，暂停自动提取与回填，保留人工读改，核对已迁移行再恢复。 |
| 会话轮次与归档 | 为新写增加轮次或归档标识，旧消息保持可读，无法证明配对的旧消息保留原顺序依据。新路径先生成私有版本并与 MySQL 快照比对，匹配后切换下载。 | 出现归属差异、摘要不符或重复发布时暂停创建与签发，保留已核实的不可变版本。修复后从最近成功批次重跑；不回切到有冲突的共享键。 |
| Compose、资源池与模型 | 在隔离项目完成启动和慢依赖演练，在受控实例启用新配置。记录并发、内存/连接占用、拒绝率、模型费用及审计积压。 | 超预算、积压持续增长或付费请求取消后仍运行时缩减准入并停止放量。回退保留 Redis 隔离、硬禁忌和凭据脱敏。 |

迁移脚本在后续实施时新增；已部署 Flyway 版本保持可校验。灰度前记录环境、数据量、观测窗口和现网基线。性能和费用阈值由平台据容量确定，产品侧的“必须引用资料”范围及第 21 项的规则由对应负责人给出样例。先执行不依赖这些数字的确定性用例。

## 测试环境与交付检查

- **模块回归**：Java 17 CI 运行全后端 Maven 测试，保留上一轮已通过的用例。以编号索引新增测试；07、12、13 用真实聊天编排和本地 HTTP 替身捕获事件与取消，模型不产生外部费用。
- **数据与并发**：在专用 MySQL 8.4、Redis 7 上运行 Flyway、两事务屏障、TTL 和重启用例。Testcontainers 或 CI 独立服务均可；真实依赖不可用时将集成验证记为未执行。时钟、轮次 ID 与测试身份可控；并发顺序以锁存器或屏障驱动。
- **存储与部署**：临时文件系统验证本地分支。对象存储替身验证业务契约，预签名过期和私有桶授权另用专用 OSS 测试桶核实。Compose 使用测试项目与测试卷，留存脱敏日志、对象摘要和退出状态。
- **交付记录**：每项按“原编号、规格版本、失败用例、通过用例、存量兼容、残余风险”归档。9 项 P1 建议在生产放行前逐项提供证据；14 项 P2 逐项记录责任模块和验收结果，尚未关闭的项目列明风险与排期。

## 工程实践来源

- 规格、技术计划与实施任务分开维护；TDD 先以行为测试建立反馈，再完成实现与重构。本方案采用其方法，不要求引入特定工具链。[GitHub Spec Kit](https://github.com/github/spec-kit) · [Martin Fowler · Test Driven Development](https://martinfowler.com/bliki/TestDrivenDevelopment.html)
- 03、04、11、20 依据逐请求资源授权；17、18 分别依据资源消耗控制与可升级的密码工作因子。[OWASP 授权](https://cheatsheetseries.owasp.org/cheatsheets/Authorization_Cheat_Sheet.html) · [OWASP API4](https://owasp.org/API-Security/editions/2023/en/0xa4-unrestricted-resource-consumption/) · [OWASP 密码存储](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html)
- 10、12、13、22、23 通过请求身份区分重放、独立操作与未知结果。数据库语义在实际数据库版本上验证。[AWS Builders’ Library · 幂等 API](https://aws.amazon.com/builders-library/making-retries-safe-with-idempotent-APIs/) · [Testcontainers for Java · MySQL](https://java.testcontainers.org/modules/databases/mysql/)
- 16、17 依据 Servlet 异步交回线程时的清理回调与 JDK 默认执行器行为。[Spring 6.1 AsyncHandlerInterceptor](https://docs.spring.io/spring-framework/docs/6.1.x/javadoc-api/org/springframework/web/servlet/AsyncHandlerInterceptor.html) · [Java 17 CompletableFuture](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/concurrent/CompletableFuture.html)
- 05、06、19 依据容器网络访问范围、凭据及构建上下文边界。[Redis Security](https://redis.io/docs/latest/operate/oss_and_stack/management/security/) · [Docker Build context](https://docs.docker.com/build/concepts/context/)
