# 缺口 2：Milvus 向量层双集合闭环落地计划

## 1. 现状评估

### 1.1 已实现部分
- **MilvusKnowledge** (`nuonuo-chat/service/impl/MilvusKnowledge.java`)
  - 单集合 RAG：`nuonuo_skincare_bgem3_v1`（配置可覆盖）
  - 嵌入模型：`BAAI/bge-m3`，1024 维 COSINE 距离
  - 启动时导入 JSONL 知识库（`knowledge/skincare.jsonl`，当前仅 2 条样本数据）
  - `retrieve(question)` 返回 Top-3 相似段落（阈值 ≥ 0.50）
  - 已集成入 `ChatServiceImpl.buildStructuredPrompt` 作为用户问题的参考资料注入

- **EpisodicMemory** (`nuonuo-chat/service/impl/EpisodicMemory.java`)
  - 单集合事件记录：`user_episodic_memory`
  - Schema：`source_message_id` (主键)、`user_id`、`session_id`、`event_type`（SUNBURN/ACNE_OUTBREAK/PRODUCT_INTOLERANCE）、`event_summary`、`occurred_at`、`vector` (1024维)
  - `record(message)` 过滤问句与否定句后自动分类并入库，含用户维度索引
  - `recall(userId, question)` 通过关键词触发（"上次|之前|以前|还记得|那次|当时|过去"），向量检索后与 MySQL `chat_message` 表源记录双向校验
  - 已集成入 `ChatServiceImpl.buildStructuredPrompt` 作为历史护肤事件注入

- **基础设施**
  - Docker Compose：`compose.milvus.yml` 提供 Milvus Standalone v2.5.6（本地卷持久化）
  - 嵌入调用：通过 LlmProperties 配置的 `/embeddings` 端点（`BAAI/bge-m3`）
  - 配置参数：`nuonuo.rag.endpoint`（默认 `http://127.0.0.1:19530`）、`nuonuo.rag.collection`、`nuonuo.rag.min-score`、`nuonuo.rag.import-file`

### 1.2 核心缺口
1. **知识库内容单薄**：`skincare.jsonl` 仅 2 条样本（干皮护理、防晒选择），无法覆盖成分配伍、敏感肌修护、抗老搭配、医学美容等核心护肤场景
2. **集合初始化不健壮**：
   - `MilvusKnowledge` 的 `run()` 方法在启动时导入，若 `import-file` 为空则跳过，Collection 不存在时才创建；后续启动无法增量更新
   - `EpisodicMemory` 的 `ensureCollection()` 首次调用时创建，依赖 classpath 资源 `episodic-schema.json`，Schema 变更无滚动升级机制
3. **缺乏管理工具**：无法查询当前 Collection 状态（文档数、索引状态）、手动触发重索引、或清空测试数据
4. **测试覆盖为零**：`MilvusKnowledge` 与 `EpisodicMemory` 无单元测试或集成测试，依赖外部 Milvus 实例与嵌入 API 的可用性

---

## 2. 落地目标

**目标**：将 Milvus 双集合（护肤知识库 + 用户事件记忆）从"概念验证雏形"升级为"可观测、可测试、内容充实"的生产级子系统。

**验收标准**：
1. ✅ 知识库至少 50 条高质量护肤段落（覆盖成分配伍、敏感肌、抗老、医美、防晒、清洁 6 大场景）
2. ✅ 两个 Collection 均有健康检查端点（文档数、索引状态、最近一次更新时间）
3. ✅ 集成测试覆盖：Testcontainers Milvus + 嵌入 Mock，验证 `retrieve`/`record`/`recall` 核心链路
4. ✅ 管理工具：提供开发者 CLI 或 HTTP 端点支持查询状态、手动触发重索引、清空测试数据

---

## 3. 实施计划

### 阶段 3.1：扩充护肤知识库（P0 高优）

**任务**：
- 编写 `knowledge/skincare-full.jsonl`，包含至少 50 条护肤段落：
  - **成分配伍**（15 条）：常见组合禁忌（视黄醇+水杨酸、烟酰胺+VC）、安全搭配（神经酰胺+透明质酸）、浓度建立耐受
  - **敏感肌修护**（10 条）：屏障修复（神经酰胺、积雪草、B5）、避免刺激成分、保湿封闭剂
  - **抗老搭配**（10 条）：视黄醇/A醇/Bakuchiol、抗氧化剂（VC/VE/阿魏酸）、早晚分时使用
  - **医学美容**（5 条）：光子嫩肤/微针术后护理、激光后防晒与修护、果酸换肤注意事项
  - **防晒选择**（5 条）：物理/化学防晒差异、SPF/PA 选择标准、防晒补涂时机
  - **清洁与卸妆**（5 条）：氨基酸洁面 vs 皂基、卸妆产品选择、过度清洁风险
- 段落来源：引用权威机构（AAD、FDA、EWG）、同行评审期刊、三甲医院皮肤科指南
- 格式要求：每条 `{"id":"kebab-case-id","passage":"正文 100-300 字","source":"https://..."}`
- 更新配置：`application-dev.yml` 中 `nuonuo.rag.import-file: knowledge/skincare-full.jsonl`

**工时估算**：4 小时

---

### 阶段 3.2：健康检查端点与管理工具（P0 高优）

**任务**：
- 新增 `RagManagementController` REST 端点：
  ```
  GET /api/internal/rag/status
  响应示例：
  {
    "collections": [
      {
        "name": "nuonuo_skincare_bgem3_v1",
        "type": "KNOWLEDGE",
        "documentCount": 52,
        "indexStatus": "FINISHED",
        "lastUpdatedAt": "2026-05-02T14:30:00+08:00"
      },
      {
        "name": "user_episodic_memory",
        "type": "EPISODIC",
        "documentCount": 1247,
        "indexStatus": "FINISHED",
        "lastUpdatedAt": "2026-05-02T18:45:12+08:00"
      }
    ],
    "embeddingModel": "BAAI/bge-m3",
    "milvusEndpoint": "http://127.0.0.1:19530"
  }
  ```
  
  ```
  POST /api/internal/rag/reindex?collection=nuonuo_skincare_bgem3_v1
  作用：清空指定 Collection 并从 import-file 重新导入（需手动确认参数）
  
  DELETE /api/internal/rag/episodes?userId={userId}
  作用：删除指定用户的所有 episodic 记录（用于测试清理）
  ```

- 实现要点：
  - 调用 Milvus `/v2/vectordb/collections/describe` 与 `/v2/vectordb/entities/query` 获取统计
  - 重索引操作需 `@PreAuthorize("hasRole('ADMIN')")` 权限守卫（当前无认证体系则先用 `@Profile("dev")` 限制仅开发环境可用）
  - 返回 JSON 而非 SSE，便于运维脚本调用

**工时估算**：3 小时

---

### 阶段 3.3：集成测试覆盖（P1 中优）

**任务**：
- 新增 `nuonuo-chat/src/test/java/com/nuonuo/chat/service/impl/MilvusKnowledgeIntegrationTest.java`
- 新增 `nuonuo-chat/src/test/java/com/nuonuo/chat/service/impl/EpisodicMemoryIntegrationTest.java`
- 技术选型：
  - **Testcontainers Milvus**（`org.testcontainers:milvus`）启动独立 Milvus Standalone 容器
  - **嵌入 Mock**：WireMock 或 MockWebServer 模拟 `/embeddings` 端点，返回固定 1024 维零向量（测试关注链路而非召回效果）
- 测试用例：
  - `MilvusKnowledgeIntegrationTest`：
    - 启动时导入 3 条测试 passage，验证 Collection 创建成功
    - `retrieve("保湿精华")` 返回非空列表，验证向量检索链路
    - `retrieve("不存在的关键词")` 返回空列表或低于阈值
  - `EpisodicMemoryIntegrationTest`：
    - 插入 2 条用户事件（`userId=u-test`，event_type=SUNBURN），验证 `record()` 成功
    - `recall("u-test", "上次晒伤是什么时候")` 触发召回并返回源记录
    - `recall("u-other", "...")` 不跨用户泄露

**依赖补充**：
```xml
<dependency>
    <groupId>org.testcontainers</groupId>
    <artifactId>milvus</artifactId>
    <version>1.19.3</version>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>com.squareup.okhttp3</groupId>
    <artifactId>mockwebserver</artifactId>
    <scope>test</scope>
</dependency>
```

**工时估算**：5 小时

---

### 阶段 3.4：Schema 变更与滚动升级机制（P2 低优，可延后）

**任务**：
- 当前 Schema 硬编码在 `episodic-schema.json`，若字段新增（如 `event_severity`）需手动删除 Collection 重建
- 设计方案：
  - Collection 命名增加版本后缀：`user_episodic_memory_v2`
  - `EpisodicMemory` 启动时检测最新版本，自动迁移旧版本数据（向量直接复制，新字段填默认值）
  - 迁移完成后删除旧 Collection（需配置开关 `nuonuo.rag.auto-migrate: true`）
- 此阶段暂不实施，记录为技术债务

---

## 4. 风险与依赖

| 风险 | 影响 | 缓解措施 |
|------|------|----------|
| Testcontainers 在 CI 环境启动失败 | 集成测试跳过或失败 | GitHub Actions 添加 Docker-in-Docker 权限；本地优先验证 |
| 嵌入 API 配额耗尽导入卡住 | 知识库导入失败 | 导入时增加指数退避重试；分批导入 50 条分 5 批，每批间隔 2s |
| 知识库段落来源无权引用 | 法律风险 | 仅引用 Creative Commons / 政府机构公开资料，标注来源 URL |
| 管理端点暴露无认证守卫 | 生产环境数据被恶意清空 | 当前用 `@Profile("dev")` 限制；后续接入 Spring Security 后补充 RBAC |

---

## 5. 交付物清单

1. **代码**：
   - `knowledge/skincare-full.jsonl`（≥ 50 条）
   - `RagManagementController.java`（健康检查 + 重索引端点）
   - `MilvusKnowledgeIntegrationTest.java`
   - `EpisodicMemoryIntegrationTest.java`
   - `nuonuo-chat/pom.xml` 补充 Testcontainers 依赖

2. **配置变更**：
   - `application-dev.yml`：`nuonuo.rag.import-file: knowledge/skincare-full.jsonl`

3. **文档**：
   - `docs/rag-operations.md`：运维手册（如何查看 Collection 状态、手动触发重索引、故障排查）

4. **测试验证**：
   - 本地运行 `mvn verify -Dtest=MilvusKnowledgeIntegrationTest` 通过
   - 本地启动服务后调用 `GET /api/internal/rag/status` 返回 2 个 Collection 统计
   - 对话测试："水杨酸和视黄醇可以一起用吗" 触发知识库召回并在回复中引用段落来源

---

## 6. 后续演进方向

- **阶段 4**：集合分片与多租户隔离（单用户 episodic 数据量 > 10 万条时考虑按 `userId` 分 partition）
- **阶段 5**：混合检索（向量 + 关键词 BM25，Milvus 2.5+ 原生支持）
- **阶段 6**：向量模型升级（bge-m3 → bge-large-zh-v1.5 或多语言模型），需重新嵌入全量知识库

---

**计划编写时间**：2026-05-02  
**预计总工时**：12 小时（3.1: 4h + 3.2: 3h + 3.3: 5h）  
**优先级排序**：3.1（知识库扩充）→ 3.2（管理端点）→ 3.3（集成测试）→ 3.4（延后）
