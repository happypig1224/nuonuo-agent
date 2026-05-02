# 压测与并发问题修复计划

2026-12-02 · 工程修复计划 · 基于本地生产演练、10 并发 Playwright 测试与 k6 压测结果

## 1. 待解决核心问题

1. **高并发认证接口 CPU 饱和（P1）**
   - **现象**：10 用户并发注册时，`PBKDF2WithHmacSHA256`（600,000 次迭代）同时抢占单机 CPU，导致 10 个请求在 15s 内全部超时。
   - **原因**：`UserServiceImpl` 未限制密码哈希计算并发度，也未对注册/登录入口做令牌桶限流。
   - **修复方案**：
     - 在 `UserServiceImpl` 中引入有界计算信号量（`Semaphore`，上限按 `Runtime.getRuntime().availableProcessors()` 配置），超出等待超时直接返回 `429`（请稍后再试）。
     - 在网关或 `AuthInterceptor` 前增加基于 Redis 滑动窗口的 IP/账号级限流。
   - **验收标准**：10 并发注册/登录压测下，受控请求正常返回 `200`，超限请求稳定返回 `429`，CPU 不出现长时间 100% 假死。

2. **压测环境网络可达性与脚本执行（P2）**
   - **现象**：Docker 容器内 `grafana/k6` 访问 `host.docker.internal:8080` 返回 100% 失败（`3.78ms` 快速拒绝）。
   - **修复方案**：
     - 在宿主机安装 `k6` CLI 直接压测 `http://127.0.0.1:8080`，或在后端压测配置中临时绑定 `0.0.0.0:8080` 并放行防火墙规则。
   - **验收标准**：`k6 run nuonuo-h5/tests/k6_load_test.js` 在 20 VUs 下完成注册、成分校验、SSE 聊天三段链路，`errors < 5%`、`p(95) < 3000ms`。

3. **代码规范遗留项清理（P2）**
   - **现象**：`AlertEvent.java` 与 `MilvusKnowledge.java` 仍存在 Java `record`；`ChatArchiveJob`、`MilvusKnowledge`、`LlmClient` 存在 `Map<String, Object>` 契约。
   - **修复方案**：按项目 Java 手册 §3.4 与 §3.6 统一替换为标准 POJO JavaBean 与强类型 DTO。
   - **验收标准**：全库扫描 `record` 与 `Map<String, Object>` 命数为 0，`mvn test -q` 全部通过。
