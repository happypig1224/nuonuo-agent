package com.nuonuo.chat.controller;

import com.nuonuo.chat.dto.RagStatusResponse;
import com.nuonuo.chat.service.RagManagementService;
import com.nuonuo.common.model.Result;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * RAG 向量层管理端点，仅在 dev 环境激活。
 *
 * <p>提供三个内部运维接口：
 * <ul>
 *   <li>{@code GET  /api/internal/rag/status}  — 查询两个 Collection 的健康状态</li>
 *   <li>{@code POST /api/internal/rag/reindex} — 清空知识库 Collection 并重新导入</li>
 *   <li>{@code DELETE /api/internal/rag/episodes} — 删除指定用户的 episodic 记录</li>
 * </ul>
 *
 * <p>生产环境通过 {@code @Profile("dev")} 保护，不注册任何路由。
 * 后续接入 Spring Security 后应补充 ROLE_ADMIN 权限守卫。
 */
@Profile("dev")
@RestController
@RequestMapping("/api/internal/rag")
public class RagManagementController {

    private final RagManagementService ragManagementService;

    public RagManagementController(RagManagementService ragManagementService) {
        this.ragManagementService = ragManagementService;
    }

    /**
     * 查询两个 Milvus Collection（护肤知识库 + 用户事件记忆）的健康状态。
     *
     * <p>响应示例：
     * <pre>{@code
     * {
     *   "code": "00000",
     *   "data": {
     *     "collections": [
     *       {
     *         "name": "nuonuo_skincare_bgem3_v1",
     *         "type": "KNOWLEDGE",
     *         "exists": true,
     *         "documentCount": 166,
     *         "indexStatus": "Finished"
     *       },
     *       {
     *         "name": "user_episodic_memory",
     *         "type": "EPISODIC",
     *         "exists": true,
     *         "documentCount": 42,
     *         "indexStatus": "Finished"
     *       }
     *     ],
     *     "embeddingModel": "BAAI/bge-m3",
     *     "milvusEndpoint": "http://127.0.0.1:19530"
     *   }
     * }
     * }</pre>
     */
    @GetMapping("/status")
    public Result<RagStatusResponse> status() {
        return Result.success(ragManagementService.getStatus());
    }

    /**
     * 清空知识库 Collection 并从 importFile 重新向量化导入。
     *
     * <p>操作不可逆，执行前确认 importFile 配置正确。
     * 重索引期间 RAG 检索降级返回空结果。
     */
    @PostMapping("/reindex")
    public Result<Map<String, String>> reindex() {
        ragManagementService.reindexKnowledge();
        return Result.success(Map.of("message", "reindex triggered successfully"));
    }

    /**
     * 删除指定用户的所有 episodic 记录，用于测试数据清理。
     *
     * @param userId 目标用户 ID（必填）
     */
    @DeleteMapping("/episodes")
    public Result<Map<String, Object>> deleteEpisodes(@RequestParam("userId") String userId) {
        long deleted = ragManagementService.deleteEpisodicByUser(userId);
        return Result.success(Map.of("userId", userId, "deletedCount", deleted));
    }
}
