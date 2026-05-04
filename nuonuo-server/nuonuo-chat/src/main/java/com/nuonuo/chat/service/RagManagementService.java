package com.nuonuo.chat.service;

import com.nuonuo.chat.dto.RagStatusResponse;

/**
 * RAG 向量层管理服务：健康状态查询、重索引、测试数据清理。
 */
public interface RagManagementService {

    /**
     * 查询两个 Collection（护肤知识库 + 用户事件记忆）的健康状态。
     */
    RagStatusResponse getStatus();

    /**
     * 清空知识库 Collection 并从 importFile 重新导入（仅开发环境）。
     */
    void reindexKnowledge();

    /**
     * 删除指定用户的所有 episodic 记录（用于测试清理，仅开发环境）。
     *
     * @param userId 目标用户 ID
     * @return 实际删除的条目数
     */
    long deleteEpisodicByUser(String userId);
}
