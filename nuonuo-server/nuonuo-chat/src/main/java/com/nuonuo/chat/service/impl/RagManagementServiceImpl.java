package com.nuonuo.chat.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.nuonuo.chat.dto.RagStatusResponse;
import com.nuonuo.chat.dto.RagStatusResponse.CollectionStat;
import com.nuonuo.chat.service.RagManagementService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * RAG 向量层管理服务实现。
 *
 * <p>通过复用 {@link MilvusKnowledge#call} 调用 Milvus RESTful API，
 * 查询 Collection 状态、文档数与索引进度，并提供重索引与测试数据清理能力。
 */
@Service
public class RagManagementServiceImpl implements RagManagementService {

    private static final Logger log = LoggerFactory.getLogger(RagManagementServiceImpl.class);

    private static final String EMBEDDING_MODEL = "BAAI/bge-m3";
    private static final String EPISODIC_COLLECTION = "user_episodic_memory";

    private final MilvusKnowledge milvusKnowledge;
    private final String endpoint;
    private final String knowledgeCollection;

    public RagManagementServiceImpl(
            MilvusKnowledge milvusKnowledge,
            @Value("${nuonuo.rag.endpoint:http://127.0.0.1:19530}") String endpoint,
            @Value("${nuonuo.rag.collection:nuonuo_skincare_bgem3_v1}") String knowledgeCollection) {
        this.milvusKnowledge = milvusKnowledge;
        this.endpoint = endpoint;
        this.knowledgeCollection = knowledgeCollection;
    }

    @Override
    public RagStatusResponse getStatus() {
        CollectionStat knowledgeStat = queryCollectionStat(knowledgeCollection, "KNOWLEDGE");
        CollectionStat episodicStat = queryCollectionStat(EPISODIC_COLLECTION, "EPISODIC");

        RagStatusResponse response = new RagStatusResponse();
        response.setCollections(List.of(knowledgeStat, episodicStat));
        response.setEmbeddingModel(EMBEDDING_MODEL);
        response.setMilvusEndpoint(endpoint);
        return response;
    }

    @Override
    public void reindexKnowledge() {
        try {
            boolean exists = milvusKnowledge.call(knowledgeCollection, "collections/has", Map.of())
                    .required("has").asBoolean();
            if (exists) {
                milvusKnowledge.call(knowledgeCollection, "collections/drop", Map.of());
                log.info("Dropped collection {} for reindex", knowledgeCollection);
            }
            milvusKnowledge.run();
            log.info("Reindex completed for collection {}", knowledgeCollection);
        } catch (Exception ex) {
            throw new IllegalStateException("Reindex failed: " + ex.getMessage(), ex);
        }
    }

    @Override
    public long deleteEpisodicByUser(String userId) {
        try {
            String filter = "user_id == \"" + userId.replace("\"", "") + "\"";
            JsonNode result = milvusKnowledge.call(EPISODIC_COLLECTION, "entities/delete",
                    Map.of("filter", filter));
            long deleted = result.path("deletedCount").asLong(0L);
            log.info("Deleted {} episodic records for userId={}", deleted, userId);
            return deleted;
        } catch (Exception ex) {
            throw new IllegalStateException("Delete episodic failed for userId=" + userId + ": " + ex.getMessage(), ex);
        }
    }

    // ── 私有方法 ──────────────────────────────────────────────────────────────

    /**
     * 查询单个 Collection 的文档数与索引状态，异常时降级返回 exists=false。
     */
    private CollectionStat queryCollectionStat(String collectionName, String type) {
        CollectionStat stat = new CollectionStat();
        stat.setName(collectionName);
        stat.setType(type);

        try {
            boolean exists = milvusKnowledge.call(collectionName, "collections/has", Map.of())
                    .required("has").asBoolean();
            stat.setExists(exists);

            if (!exists) {
                stat.setDocumentCount(0L);
                stat.setIndexStatus("NOT_EXIST");
                return stat;
            }

            // 文档数：通过 collections/describe 的 rowCount 字段获取
            JsonNode describeData = milvusKnowledge.call(collectionName, "collections/describe", Map.of());
            long rowCount = describeData.path("rowCount").asLong(-1L);
            stat.setDocumentCount(rowCount);

            // 索引状态：通过 indexes/describe 获取 vector 字段索引进度
            JsonNode indexData = milvusKnowledge.call(collectionName, "indexes/describe",
                    Map.of("indexName", "vector"));
            String indexState = indexData.path("indexState").asText("UNKNOWN");
            stat.setIndexStatus(indexState);

        } catch (Exception ex) {
            log.warn("Failed to query collection stat for {}: {}", collectionName, ex.getMessage());
            stat.setExists(false);
            stat.setDocumentCount(-1L);
            stat.setIndexStatus("QUERY_FAILED");
        }

        return stat;
    }
}
