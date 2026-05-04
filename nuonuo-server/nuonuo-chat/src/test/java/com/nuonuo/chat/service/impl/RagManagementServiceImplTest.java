package com.nuonuo.chat.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nuonuo.chat.dto.RagStatusResponse;
import com.nuonuo.chat.dto.RagStatusResponse.CollectionStat;
import com.nuonuo.common.config.LlmProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RagManagementServiceImpl} 契约层集成测试，Milvus 由 {@link FakeVectorBackend} 模拟。
 */
class RagManagementServiceImplTest {

    private static final String KNOWLEDGE = "test_skincare_v1";

    private FakeVectorBackend backend;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() throws IOException {
        backend = FakeVectorBackend.start();
    }

    @AfterEach
    void tearDown() {
        backend.stop();
    }

    @Test
    void getStatusShouldReportCountAndIndexStateForExistingCollections() {
        backend.stub("collections/has", "{\"code\":0,\"data\":{\"has\":true}}");
        backend.stub("collections/describe", "{\"code\":0,\"data\":{\"rowCount\":166}}");
        backend.stub("indexes/describe", "{\"code\":0,\"data\":{\"indexState\":\"Finished\"}}");

        RagStatusResponse status = newService("").getStatus();

        assertEquals("BAAI/bge-m3", status.getEmbeddingModel());
        assertEquals(backend.baseUrl(), status.getMilvusEndpoint());
        assertEquals(2, status.getCollections().size());

        CollectionStat knowledge = status.getCollections().get(0);
        assertEquals(KNOWLEDGE, knowledge.getName());
        assertEquals("KNOWLEDGE", knowledge.getType());
        assertTrue(knowledge.isExists());
        assertEquals(166L, knowledge.getDocumentCount());
        assertEquals("Finished", knowledge.getIndexStatus());

        CollectionStat episodic = status.getCollections().get(1);
        assertEquals("user_episodic_memory", episodic.getName());
        assertEquals("EPISODIC", episodic.getType());
    }

    @Test
    void getStatusShouldReportNotExistWithoutDescribing() {
        backend.stub("collections/has", "{\"code\":0,\"data\":{\"has\":false}}");

        RagStatusResponse status = newService("").getStatus();

        for (CollectionStat stat : status.getCollections()) {
            assertFalse(stat.isExists());
            assertEquals(0L, stat.getDocumentCount());
            assertEquals("NOT_EXIST", stat.getIndexStatus());
        }
        assertEquals(List.of("collections/has", "collections/has"), backend.operations(),
                "集合不存在时不应继续调用 describe");
    }

    @Test
    void getStatusShouldDegradeInsteadOfThrowingWhenMilvusFails() {
        // 健康检查本身不能因 Milvus 故障而 500，应降级为 QUERY_FAILED 供运维识别
        backend.stub("collections/has", "{\"code\":65535,\"message\":\"service unavailable\"}");

        RagStatusResponse status = newService("").getStatus();

        for (CollectionStat stat : status.getCollections()) {
            assertFalse(stat.isExists());
            assertEquals(-1L, stat.getDocumentCount());
            assertEquals("QUERY_FAILED", stat.getIndexStatus());
        }
    }

    @Test
    void reindexShouldDropExistingCollectionThenReimport() throws Exception {
        // drop 之后集合不存在，导入阶段应重新创建
        backend.stub("collections/has", "{\"code\":0,\"data\":{\"has\":true}}");
        Path corpus = Files.createTempFile("reindex-", ".jsonl");
        Files.writeString(corpus,
                "{\"id\":\"aad-dry-01\",\"passage\":\"洗浴后趁皮肤湿润涂抹保湿霜。\",\"source\":\"https://www.aad.org/a\"}\n");
        corpus.toFile().deleteOnExit();

        newService(corpus.toString()).reindexKnowledge();

        List<String> ops = backend.operations();
        assertEquals("collections/has", ops.get(0));
        assertEquals("collections/drop", ops.get(1));
        assertTrue(ops.contains("entities/upsert"), "drop 后应重新写入知识段落");
    }

    @Test
    void reindexShouldWrapFailureWithContext() {
        backend.stub("collections/has", "{\"code\":0,\"data\":{\"has\":false}}");

        // import-file 指向不存在的文件
        RagManagementServiceImpl service = newService("does-not-exist.jsonl");
        IllegalStateException ex = assertThrows(IllegalStateException.class, service::reindexKnowledge);

        assertTrue(ex.getMessage().startsWith("Reindex failed"));
    }

    @Test
    void deleteEpisodicShouldFilterByUserAndReturnDeletedCount() throws Exception {
        backend.stub("entities/delete", "{\"code\":0,\"data\":{\"deletedCount\":7}}");

        long deleted = newService("").deleteEpisodicByUser("u-alice");

        assertEquals(7L, deleted);
        String body = backend.requestBodies().get(backend.operations().indexOf("entities/delete"));
        assertEquals("user_id == \"u-alice\"", mapper.readTree(body).required("filter").asText());
        assertEquals("user_episodic_memory", mapper.readTree(body).required("collectionName").asText());
    }

    @Test
    void deleteEpisodicShouldStripQuotesToPreventFilterInjection() throws Exception {
        backend.stub("entities/delete", "{\"code\":0,\"data\":{\"deletedCount\":0}}");

        // 若不处理引号，该输入会把过滤条件扩成"删除所有用户"
        newService("").deleteEpisodicByUser("x\" or user_id != \"");

        String body = backend.requestBodies().get(backend.operations().indexOf("entities/delete"));
        assertEquals("user_id == \"x or user_id != \"", mapper.readTree(body).required("filter").asText(),
                "引号被移除后整个输入只能作为一个字符串字面量");
    }

    private RagManagementServiceImpl newService(String importFile) {
        LlmProperties llm = new LlmProperties();
        llm.setBaseUrl(backend.baseUrl());
        llm.setApiKey("test-key");
        MilvusKnowledge knowledge = new MilvusKnowledge(llm, mapper, backend.baseUrl(), KNOWLEDGE, 0.5, importFile);
        return new RagManagementServiceImpl(knowledge, backend.baseUrl(), KNOWLEDGE);
    }
}
