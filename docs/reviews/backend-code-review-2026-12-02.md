# 后端对抗性代码审查

审查日期为 2026-12-02，基线为 `main` 的 `ed74e8f`。面向后端维护者和发布负责人。覆盖七个 Maven 子模块、Flyway 建表和种子数据、生产与开发配置、Docker 部署模板、CI 与现有后端测试。按当前仓库快照评审存量行为。

## 发布判断

建议暂缓生产放行。本次记录 9 项 P1 和 14 项 P2。P1 涉及用户数据隔离、护肤安全、主要功能或部署可用性；P2 涉及可明确触发的数据一致性、可靠性、安全加固或规范缺口。优先修复规则判定到回复之间的断点、账号注销失效和归档隔离，再处理默认部署与历史完整性。各项影响按列出的前提判断。

## 验证证据

- 执行 `mvn -B -f nuonuo-server/pom.xml clean test`，Maven 3.9.11、JDK 21.0.12、编译目标 Java 17、Spring Boot 3.3.5。21 个测试全部通过，0 失败、0 错误、0 跳过。按模块计数为 common 5、chat 7、media 4、bootstrap 5；user、ingredient、memory 没有可执行测试。
- 另做隔离对照。真实成分判定器载入两条合成字典项和一条严格禁用规则，真实聊天编排接收该结果，Mapper、检索和模型使用替身。捕获的模型调用显示 `matched=1; guardNotice=null; ruleAdviceInModelInput=false`。这验证了规则建议在传递时丢失。实际模型输出未采样。原有聊天测试同时构造了非空冲突和非空保守提示，生产判定器在命中冲突时不会返回这种组合。
- 除上述对照和仓库测试，其余项由源码、SQL、配置与框架契约交叉核实。未连接线上服务，未对真实账号或数据发请求，未启动完整容器栈，未执行依赖漏洞库扫描或真实 MySQL、Redis、Milvus、OSS 故障演练。生产网络可达性、网关配额、桶策略及实际线上版本待核实。
- 核实了已有隔离措施：普通历史查询按服务端用户标识和会话共同过滤；情景记忆检索同时限制用户并回查源消息；手动记忆修改检查归属、活动状态和更新行数。归档隔离问题发生在查询之后的对象键转换。[ChatServiceImpl.java L78](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L78)、[EpisodicMemory.java L71](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/EpisodicMemory.java#L71)、[MemoryServiceImpl.java L55](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L55)。

## 审查发现

### 01 · P1 · 确定性禁忌只到了警告卡，没有进入模型约束

成分服务在已有冲突时把 guardNotice 置空。聊天组装模型输入时只读取 guardNotice，警告卡只展示列表第一条；系统提示词也没有本次命中的规则。用户可能同时看到禁用卡和相矛盾的生成建议。

整改与验收：由服务端渲染明确禁用结论，按严重度处理全部命中项，并把允许生成的内容限制在已核准的处置范围。用真实规则走聊天入口，断言卡片、模型参数和最终输出一致；覆盖同时命中谨慎与禁用两类规则。

依据：架构 §5.4、手册 §6.2。[ChatServiceImpl.java L281](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L281)、[IngredientCheckServiceImpl.java L159](../../nuonuo-server/nuonuo-ingredient/src/main/java/com/nuonuo/ingredient/service/impl/IngredientCheckServiceImpl.java#L159)、[ChatServiceImplTest.java L78](../../nuonuo-server/nuonuo-chat/src/test/java/com/nuonuo/chat/service/impl/ChatServiceImplTest.java#L78)。

### 02 · P1 · 成分检查异常被解释为普通对话

safeCheckIngredients 捕获异常返回 null，调用方据此发送 NORMAL 状态并继续调用模型。规则组件失效时，系统仍可能给出配伍建议。

整改与验收：区分检查通过、命中、检查不可用三种结果。用异常替身断言成分咨询收到确定的保守回复，并且常规模型路径没有被调用。

依据：项目四层防御、手册 §3.7。[ChatServiceImpl.java L249](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L249)、[ChatServiceImpl.java L105](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L105)。

### 03 · P1 · 注销账号后，其他设备的登录会话仍然有效

每次登录都签发独立的七天令牌。注销只删除当前令牌，拦截器只查令牌对应的用户标识；历史和记忆接口随后直接按该标识查询。其他已登录设备可继续访问剩余数据，最长至其令牌到期。

整改与验收：在账号状态变更时使该账号所有会话失效，明确数据库与 Redis 部分失败时的处理。验收应覆盖双设备注销、撤销失败后重试，以及聊天和记忆接口返回未认证。

依据：手册 §3.7、§7.1；阿里手册 PDF 第 26 页；OWASP 授权。[UserServiceImpl.java L120](../../nuonuo-server/nuonuo-user/src/main/java/com/nuonuo/user/service/impl/UserServiceImpl.java#L120)、[AuthInterceptor.java L51](../../nuonuo-server/nuonuo-bootstrap/src/main/java/com/nuonuo/bootstrap/interceptor/AuthInterceptor.java#L51)、[RedisConstant.java L21](../../nuonuo-server/nuonuo-common/src/main/java/com/nuonuo/common/constant/RedisConstant.java#L21)。

### 04 · P1 · 不同账号或会话可能覆盖同一个历史归档对象

账号与会话允许的字符范围大于对象键允许的范围。不同标识经替换后可能相同，而归档文件名固定。归档写入会覆盖同键内容，仍在有效期的签名链接也会指向更新后的内容。此影响取决于对应标识是否发生碰撞。

整改与验收：用不可变内部 ID 和唯一归档版本构造对象键，保存原始归属。为两个不同账号和两个不同会话分别验证键唯一，重复写入后旧版本内容稳定。

依据：手册 §6.1、§7.1；阿里手册 PDF 第 26 页。[MediaAssetServiceImpl.java L84](../../nuonuo-server/nuonuo-media/src/main/java/com/nuonuo/media/service/impl/MediaAssetServiceImpl.java#L84)、[MediaAssetServiceImpl.java L139](../../nuonuo-server/nuonuo-media/src/main/java/com/nuonuo/media/service/impl/MediaAssetServiceImpl.java#L139)、[RegisterRequest.java L15](../../nuonuo-server/nuonuo-user/src/main/java/com/nuonuo/user/dto/RegisterRequest.java#L15)。

### 05 · P1 · 部署模板把认证会话所在的 Redis 发布到宿主机

deploy 的 Compose 将 Redis 端口发布到所有宿主机接口，服务启动参数没有设置认证，示例的 Redis 密码也未传入 Redis 服务。网络可达方是否能访问还取决于实际运行配置和网络策略；仓库默认值缺少这层隔离。

整改与验收：移除不必要的宿主机发布，为应用配置 Redis ACL 或认证，检查最终 Compose 配置与专用网络中的访问策略。

依据：手册 §7.1；Redis 官方安全指南。[docker-compose.yml L25](../../deploy/docker-compose.yml#L25)、[AuthInterceptor.java L51](../../nuonuo-server/nuonuo-bootstrap/src/main/java/com/nuonuo/bootstrap/interceptor/AuthInterceptor.java#L51)。

### 06 · P1 · 开发者按部署模板启动时，后端连接到应用容器自己

Makefile 指向部署 Compose，server 只导入模板变量。模板提供 MYSQL_*、REDIS_PASSWORD、OPENAI_*，应用默认启用 dev，查找 SPRING_DATASOURCE_*、SPRING_DATA_REDIS_* 和 LLM_*。按模板启动时 Flyway 尝试访问应用容器的回环地址，模型密钥也不会按模板注入。

整改与验收：显式选择部署 profile，把容器内服务名、端口、凭据与模型变量映射到 Spring 使用的名称。用全新卷、模板环境启动，验收 Flyway 完成、健康检查和一次登录。

依据：手册 §7.2、§5.3。[docker-compose.yml L47](../../deploy/docker-compose.yml#L47)、[.env.example L2](../../deploy/.env.example#L2)、[application.yml L9](../../nuonuo-server/nuonuo-bootstrap/src/main/resources/application.yml#L9)、[application-dev.yml L3](../../nuonuo-server/nuonuo-bootstrap/src/main/resources/application-dev.yml#L3)。

### 07 · P1 · 参考资料服务故障会中断普通聊天及无密钥降级

每次聊天组装提示词都同步执行 embedding 和知识检索。任一服务异常都会在 isConfigured 检查前退出；部署 Compose 也没有提供默认回环地址所指向的 Milvus。聊天测试使用模拟检索服务。

整改与验收：按产品约定明确哪些问题需要检索。普通对话和无密钥模式应能给出相应结果，必须依赖资料的问题应明确告知资料不可用。分别验证 embedding 失败、集合缺失和无密钥启动。

依据：手册 §3.7、§6.2。[ChatServiceImpl.java L297](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L297)、[ChatServiceImpl.java L122](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L122)、[MilvusKnowledge.java L73](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/MilvusKnowledge.java#L73)。

### 08 · P1 · 完整历史被截断为最早的 100 条

普通历史、手动导出和定时归档共用升序 LIMIT 100 的查询。第 101 条起既不会出现在该接口，也不会进入导出文件。相同秒的消息还缺少第二排序键。源表仍保留这些消息。

整改与验收：历史接口提供稳定游标，归档读取全部分页并核对数量。用超 100 条、时间戳相同的消息核对首尾 ID、总数和顺序。

依据：手册 §4.1、§5.3、§6.1。[ChatServiceImpl.java L80](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L80)、[ChatArchiveJob.java L64](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/job/ChatArchiveJob.java#L64)、[ChatController.java L55](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/controller/ChatController.java#L55)。

### 09 · P1 · 过敏与不耐受记忆会互相覆盖

多个不耐受项共用 INTOLERANCE 键，每条消息只取第一个命中项。分两次告知不同过敏信息时，后一次更新还会替换前一项。后续对话只能读取剩下的一条。

整改与验收：按独立事实保存用户明确自述的不耐受项，保留手动更正与删除语义。验证一次提及两项、分次提及、否认某项和手动删除后生成的档案。

依据：手册 §3.5、§4.2、§6.2。[MemoryServiceImpl.java L112](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L112)、[MemoryServiceImpl.java L140](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L140)、[ChatServiceImpl.java L276](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L276)。

### 10 · P2 · 定时归档会反复处理同一批会话

任务按最早时间取 100 个过期会话，成功后只记录日志和计数，未写归档状态或水位。只要这批旧会话没有新消息，下一轮仍选中它们，后续会话可能长期得不到归档，每次上传还会新增一条元数据。

整改与验收：记录带版本的归档状态，让任务可领取、可重试并可跳过已完成版本。用 101 个过期会话执行两轮，再加入并发工作实例验证。

依据：手册 §3.8、§6.1。[ChatMessageMapper.java L19](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/mapper/ChatMessageMapper.java#L19)、[ChatArchiveJob.java L66](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/job/ChatArchiveJob.java#L66)、[MediaAssetServiceImpl.java L119](../../nuonuo-server/nuonuo-media/src/main/java/com/nuonuo/media/service/impl/MediaAssetServiceImpl.java#L119)。

### 11 · P2 · 归档日志包含有效的私有下载凭证

OSS 分支签发 15 分钟有效的完整 URL，定时任务原样记录到 INFO 日志，数据库也存储该短期 URL。日志读取者在有效期内可能读取私人聊天，过期后持久化地址又失去用途。

整改与验收：只保存对象键、归属及版本，读操作重新鉴权签名；日志只记归档 ID、条数和结果。用测试签名标记校验日志和元数据。

依据：手册 §3.7、§6.1。[ChatArchiveJob.java L67](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/job/ChatArchiveJob.java#L67)、[MediaAssetServiceImpl.java L101](../../nuonuo-server/nuonuo-media/src/main/java/com/nuonuo/media/service/impl/MediaAssetServiceImpl.java#L101)、[MediaAssetServiceImpl.java L117](../../nuonuo-server/nuonuo-media/src/main/java/com/nuonuo/media/service/impl/MediaAssetServiceImpl.java#L117)。

### 12 · P2 · 流式输出已经发给用户后仍从头重试

模型客户端对包括输出回调失败在内的异常重试，并可再切换备用模型。若首段已送达，第二次生成会追加到同一个 SSE 和回复缓冲区，造成重字、相互矛盾的回答或重复计费。

整改与验收：仅在首个可见片段之前重试可恢复的上游错误。区分客户端断开、读取失败和明确终止，断开后取消请求。用模拟上游在首段前后分别中断验证。

依据：手册 §3.8、§6.2。[LlmClient.java L154](../../nuonuo-server/nuonuo-common/src/main/java/com/nuonuo/common/utils/LlmClient.java#L154)、[LlmClient.java L127](../../nuonuo-server/nuonuo-common/src/main/java/com/nuonuo/common/utils/LlmClient.java#L127)、[ChatServiceImpl.java L130](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L130)。

### 13 · P2 · 聊天发送完成事件早于消息持久化

done 发出后才将用户消息与回复分开异步插入，写入失败只记日志。立即读取历史可能缺失，新旧消息也可能乱序或只保存一侧。无密钥回复直接写 SSE，回复缓冲为空时整轮跳过保存。

整改与验收：以稳定的轮次 ID 原子保存消息对，或在完成前交给可恢复的持久队列。验证立即读取、单次写失败、重复投递和无密钥回复。

依据：手册 §2.3、§3.8。[ChatServiceImpl.java L157](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L157)、[ChatServiceImpl.java L161](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L161)、[ChatServiceImpl.java L329](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L329)。

### 14 · P2 · 用户删除记忆后，同轮其他画像提取也可能回滚

提取器只查 ACTIVE；删除墓碑仍占有 (user_id, profile_key, version) 唯一键。相同键再次出现时，插入默认版本 1 会产生唯一键冲突，事务内其他有效提取也会回滚。上层捕获异常后继续完成聊天。

整改与验收：查询并尊重墓碑，以数据库条件更新处理并发和版本；对一个删除过的键和一个全新键共同出现的场景验证物理行、事务结果及 SSE。

依据：手册 §3.8、§4.2、§5.3。[MemoryServiceImpl.java L136](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L136)、[MemoryServiceImpl.java L153](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L153)、[V20261127_01__init_schema.sql L34](../../nuonuo-server/nuonuo-bootstrap/src/main/resources/db/migration/V20261127_01__init_schema.sql#L34)。

### 15 · P2 · 并发自动提取可能恢复用户已删除的记忆

自动提取查出 ACTIVE 实体后用整实体 updateById 写回。实体带有读到的旧状态，更新条件缺少业务状态和版本。若用户删除在读取与更新之间提交，旧实体可把状态写回 ACTIVE。

整改与验收：更新只写目标字段，要求当前状态和期望版本同时匹配并校验影响行数。用屏障控制人工删除与自动提取的提交顺序。

依据：手册 §3.8、§5.3。[MemoryServiceImpl.java L142](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L142)、[MemoryServiceImpl.java L73](../../nuonuo-server/nuonuo-memory/src/main/java/com/nuonuo/memory/service/impl/MemoryServiceImpl.java#L73)。

### 16 · P2 · SSE 交还请求线程时没有清理用户上下文

认证拦截器在 preHandle 绑定 ThreadLocal/MDC，只在 afterCompletion 清理。Spring 异步请求开始时原线程会提前交还容器；后续完成回调可能由另一线程执行。认证异常还发生在已写 MDC 之后。可导致无拦截路径的日志带有上一次请求的身份或追踪信息。

整改与验收：用覆盖同步、异步派发和异常路径的清理边界。在真实 Servlet 容器复用线程验证 SSE 开始、认证失败和公开请求后的上下文。

依据：手册 §3.7；Spring 6.1 异步拦截器。[AuthInterceptor.java L55](../../nuonuo-server/nuonuo-bootstrap/src/main/java/com/nuonuo/bootstrap/interceptor/AuthInterceptor.java#L55)、[AuthInterceptor.java L60](../../nuonuo-server/nuonuo-bootstrap/src/main/java/com/nuonuo/bootstrap/interceptor/AuthInterceptor.java#L60)。

### 17 · P2 · 阻塞调用共用 JVM 公共线程池，付费入口缺少应用级配额

聊天、媒体写入和审计均通过无显式执行器的 runAsync 提交。HTTP、对象存储和数据库等待会相互挤占资源。仓库配置的治理线程池没有接入这些路径，聊天和转写也未见按用户并发与费用限额。单请求已有字段长度限制。

整改与验收：用有界执行器隔离用途，给模型和转写设置并发与预算，连接超时或断开时释放占用。用慢依赖替身验证背压、审计和恢复。外部网关配额需另行核实。

依据：手册 §3.11、§7.1；阿里手册 PDF 第 15 页；OWASP API4、JDK 17。[ChatServiceImpl.java L101](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/ChatServiceImpl.java#L101)、[MediaAssetServiceImpl.java L53](../../nuonuo-server/nuonuo-media/src/main/java/com/nuonuo/media/service/impl/MediaAssetServiceImpl.java#L53)、[IngredientCheckServiceImpl.java L184](../../nuonuo-server/nuonuo-ingredient/src/main/java/com/nuonuo/ingredient/service/impl/IngredientCheckServiceImpl.java#L184)、[WebMvcConfig.java L48](../../nuonuo-server/nuonuo-bootstrap/src/main/java/com/nuonuo/bootstrap/config/WebMvcConfig.java#L48)。

### 18 · P2 · 密码散列成本偏低，直接提高常量会使旧密码失效

当前 PBKDF2-HMAC-SHA256 迭代 10,000 次，存储格式仅含盐和散列，验证总是使用当前常量。OWASP 对该算法列出的推荐值为 600,000 次。数据库泄漏时，现有参数会降低离线猜测成本。

整改与验收：采用带算法与成本参数的版本化格式，兼容验证旧散列，登录成功后升级；测量本机验证耗时并配置登录节流。

依据：手册 §7.1；OWASP 密码存储。[UserServiceImpl.java L40](../../nuonuo-server/nuonuo-user/src/main/java/com/nuonuo/user/service/impl/UserServiceImpl.java#L40)、[UserServiceImpl.java L155](../../nuonuo-server/nuonuo-user/src/main/java/com/nuonuo/user/service/impl/UserServiceImpl.java#L155)、[UserServiceImpl.java L171](../../nuonuo-server/nuonuo-user/src/main/java/com/nuonuo/user/service/impl/UserServiceImpl.java#L171)。

### 19 · P2 · Docker 构建过滤文件没有作用于实际构建上下文

Compose 选择仓库根作为上下文，忽略文件仅位于 deploy/.dockerignore，也没有 deploy/Dockerfile.dockerignore。后端目录被整体 COPY，本机存在的环境文件和上传目录会进入构建阶段和可能的构建缓存。最终镜像只拷贝 JAR；本次未检查任何远程缓存。

整改与验收：让忽略规则作用于实际上下文，排除各层 .env、上传、日志和 target，并尽量只复制构建必需目录。用无敏感内容的占位文件验证构建上下文和中间阶段。

依据：手册 §7.1、§7.2；Docker 构建上下文。[docker-compose.yml L38](../../deploy/docker-compose.yml#L38)、[Dockerfile L12](../../deploy/Dockerfile#L12)。

### 20 · P2 · 本地归档返回的下载路径没有读取入口

未配置 OSS 时写入工作目录 uploads，再返回 /uploads/...。后端没有把该目录映射到读取接口，仓库部署也没有提供映射。现有测试只检查字符串前后缀；返回成功仍可能拿不到文件。

整改与验收：提供校验用户归属的下载接口，生产要求 OSS 时可在启动时校验依赖。以同一用户实际下载和另一用户访问被拒作为验收。

依据：手册 §5.1、§6.1。[MediaAssetServiceImpl.java L109](../../nuonuo-server/nuonuo-media/src/main/java/com/nuonuo/media/service/impl/MediaAssetServiceImpl.java#L109)、[MediaAssetServiceImplTest.java L61](../../nuonuo-server/nuonuo-media/src/test/java/com/nuonuo/media/service/impl/MediaAssetServiceImplTest.java#L61)。

### 21 · P2 · 第二层成分判定没有使用字典中的 pH 数据

迁移和实体保留 ph_min、ph_max，判定器只按两个 category 查询，修改 pH 区间不会改变路径。已有类别规则可以命中；超出已配置类别规则时回到通用提示。

整改与验收：让领域负责人明确哪些经过核准的理化规则需要 pH，哪些只按类别判定；用规则表驱动，覆盖区间边界、未知值与保守分支。未经审核的产物不宜用来推断产品实际 pH。

依据：架构 §5.4、项目四层防御。[IngredientCheckServiceImpl.java L142](../../nuonuo-server/nuonuo-ingredient/src/main/java/com/nuonuo/ingredient/service/impl/IngredientCheckServiceImpl.java#L142)、[V20261127_01__init_schema.sql L46](../../nuonuo-server/nuonuo-bootstrap/src/main/resources/db/migration/V20261127_01__init_schema.sql#L46)。

### 22 · P2 · 未知组合审计写入失败后没有补投机制

触发保守提示后，用进程内异步任务写 PENDING 行。插入异常仅记日志，进程退出也没有持久待办；审计库恢复后无法从此路径找回漏记的组合。

整改与验收：为记录赋稳定事件 ID，提供可恢复投递、去重和失败计数。验证审计库短时失败后仍只产生一条有效审计记录。

依据：手册 §2.3、§3.8；架构 §5.4。[IngredientCheckServiceImpl.java L184](../../nuonuo-server/nuonuo-ingredient/src/main/java/com/nuonuo/ingredient/service/impl/IngredientCheckServiceImpl.java#L184)、[IngredientCheckServiceImpl.java L195](../../nuonuo-server/nuonuo-ingredient/src/main/java/com/nuonuo/ingredient/service/impl/IngredientCheckServiceImpl.java#L195)。

### 23 · P2 · 告警发送失败仍占用五分钟冷却窗口

通知器先更新冷却时间，然后发送 HTTP。返回的 Future 没有消费，也不检查响应状态；网络错误或非成功响应可被静默忽略，同键后续告警仍受抑制。

整改与验收：监听完成结果并检查 HTTP 状态，为失败保留有界重试和独立指标。验收网络异常、非成功响应和相同告警恢复发送。

依据：手册 §2.3、§3.7。[WebhookAlertNotificationService.java L55](../../nuonuo-server/nuonuo-common/src/main/java/com/nuonuo/common/alert/WebhookAlertNotificationService.java#L55)、[WebhookAlertNotificationService.java L82](../../nuonuo-server/nuonuo-common/src/main/java/com/nuonuo/common/alert/WebhookAlertNotificationService.java#L82)。

## 规范与测试覆盖

项目手册 §3.4 和 §3.6 明文禁用 record，但 §10.1 仍以 record 作正例。仓库中的 AlertEvent 和 Passage 使用了 record。按项目的强制条款属于规范偏差，建议同步修正文档示例，与上述运行时缺陷分别排期。Controller 返回 Map、直接编排归档写入的情况见第 08、10 项对应入口。[AlertEvent.java L14](../../nuonuo-server/nuonuo-common/src/main/java/com/nuonuo/common/alert/AlertEvent.java#L14)、[MilvusKnowledge.java L23](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/service/impl/MilvusKnowledge.java#L23)、[ChatController.java L53](../../nuonuo-server/nuonuo-chat/src/main/java/com/nuonuo/chat/controller/ChatController.java#L53)。

测试首先补三组。成分测试串联真实规则与聊天出口，覆盖禁用、未收录和组件失败。身份与存储测试用两个身份和两台设备核对注销、私有链接归属及旧版本。MySQL 8.4 与 Redis 集成测试验证 Flyway 空库建表和升级、画像墓碑、归档跨页及并发提交。这些场景应断言数据库物理行、缓存状态和用户实际收到的结果。存量单元测试的通过状态独立记录。

## 依据与在线资料

项目主规范为 [Java 后端开发规范手册](../architecture/java-development-handbook.md) 和 [阿里巴巴 Java 开发规范手册（终极版）](../architecture/阿里巴巴Java开发规范手册(终极版).pdf)。PDF 页码按文件自首页起计。成分防御另对照 [系统架构与技术落地方案 §5.4](../03_系统架构与技术落地方案.md) 及仓库 AGENTS.md。

下列一手资料于 2026-12-02 联网查阅，分别用于核实授权范围、密码参数、资源配额、Servlet 线程生命周期、异步执行器与部署配置。

- 每次请求应验证资源权限。[OWASP Authorization Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Authorization_Cheat_Sheet.html)
- PBKDF2-HMAC-SHA256 的工作因子及旧散列升级。[OWASP Password Storage Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html)
- 并发、载荷和第三方服务费用边界。[OWASP API4:2023](https://owasp.org/API-Security/editions/2023/en/0xa4-unrestricted-resource-consumption/)
- 异步开始时容器线程的清理回调，与本项目使用的 Spring 6.1 对应。[Spring AsyncHandlerInterceptor](https://docs.spring.io/spring-framework/docs/6.1.x/javadoc-api/org/springframework/web/servlet/AsyncHandlerInterceptor.html)
- 没有指定 executor 的异步方法采用的执行器及低并行度例外。[Java 17 CompletableFuture](https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/util/concurrent/CompletableFuture.html)
- 构建上下文及按 Dockerfile 指定忽略文件的命名方式。[Docker Build context](https://docs.docker.com/build/concepts/context/)
- Redis 网络访问范围与认证。[Redis Security](https://redis.io/docs/latest/operate/oss_and_stack/management/security/)

