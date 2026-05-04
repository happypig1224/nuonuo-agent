package com.nuonuo.chat.dto;

import java.util.List;

/**
 * RAG 向量层健康状态响应 DTO。
 */
public class RagStatusResponse {

    private List<CollectionStat> collections;
    private String embeddingModel;
    private String milvusEndpoint;

    public List<CollectionStat> getCollections() {
        return collections;
    }

    public void setCollections(List<CollectionStat> collections) {
        this.collections = collections;
    }

    public String getEmbeddingModel() {
        return embeddingModel;
    }

    public void setEmbeddingModel(String embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    public String getMilvusEndpoint() {
        return milvusEndpoint;
    }

    public void setMilvusEndpoint(String milvusEndpoint) {
        this.milvusEndpoint = milvusEndpoint;
    }

    /**
     * 单个 Collection 的统计信息。
     */
    public static class CollectionStat {

        /** Collection 名称 */
        private String name;

        /** 集合类型：KNOWLEDGE（护肤知识库）或 EPISODIC（用户事件记忆） */
        private String type;

        /** 是否存在 */
        private boolean exists;

        /** 文档数量（-1 表示查询失败） */
        private long documentCount;

        /** 索引状态（Milvus 返回：FINISHED / IN_PROGRESS / FAILED / NOT_EXIST） */
        private String indexStatus;

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getType() {
            return type;
        }

        public void setType(String type) {
            this.type = type;
        }

        public boolean isExists() {
            return exists;
        }

        public void setExists(boolean exists) {
            this.exists = exists;
        }

        public long getDocumentCount() {
            return documentCount;
        }

        public void setDocumentCount(long documentCount) {
            this.documentCount = documentCount;
        }

        public String getIndexStatus() {
            return indexStatus;
        }

        public void setIndexStatus(String indexStatus) {
            this.indexStatus = indexStatus;
        }
    }
}
