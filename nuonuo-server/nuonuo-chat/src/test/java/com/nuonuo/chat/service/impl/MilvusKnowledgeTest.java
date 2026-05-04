package com.nuonuo.chat.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nuonuo.common.config.LlmProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MilvusKnowledge} 契约层集成测试。
 *
 * <p>使用 JDK 内置 HTTP 服务（见 {@link FakeVectorBackend}）同时模拟嵌入服务
 * 与 Milvus RESTful 端点，验证请求链路、响应解析、相似度阈值过滤，
 * 以及 JSONL 导入阶段的合法性校验。
 */
class MilvusKnowledgeTest {

    private static final String COLLECTION = "test_skincare_v1";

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

    // ── retrieve：阈值过滤与响应解析 ─────────────────────────────────────────

    @Test
    void retrieveShouldKeepOnlyHitsAtOrAboveThreshold() {
        // 阈值 0.50：0.91 与 0.50 命中，0.33 被过滤
        backend.stub("entities/search", """
                {"code":0,"data":[
                  {"distance":0.91,"id":"aad-dry-01","passage":"洗浴后趁皮肤湿润涂抹保湿霜。","source":"https://www.aad.org/a"},
                  {"distance":0.50,"id":"fda-aha-05","passage":"果酸会增加皮肤对紫外线的敏感性。","source":"https://www.fda.gov/b"},
                  {"distance":0.33,"id":"nih-vitc-02","passage":"相关度不足的段落。","source":"https://ods.od.nih.gov/c"}
                ]}""");

        List<MilvusKnowledge.Passage> hits = newKnowledge(0.50, "").retrieve("  保湿霜怎么用  ");

        assertEquals(2, hits.size(), "低于阈值的命中必须被过滤");
        assertEquals("aad-dry-01", hits.get(0).id());
        assertEquals("洗浴后趁皮肤湿润涂抹保湿霜。", hits.get(0).passage());
        assertEquals("https://www.aad.org/a", hits.get(0).source());
        assertEquals("fda-aha-05", hits.get(1).id(), "等于阈值的命中应当保留");

        assertEquals(List.of("entities/search"), backend.operations());
    }

    @Test
    void retrieveShouldReturnEmptyWhenAllHitsBelowThreshold() {
        backend.stub("entities/search", """
                {"code":0,"data":[
                  {"distance":0.21,"id":"x-01","passage":"无关段落。","source":"https://example.org/x"}
                ]}""");

        List<MilvusKnowledge.Passage> hits = newKnowledge(0.50, "").retrieve("不相关的问题");

        assertTrue(hits.isEmpty(), "全部低于阈值时应返回空列表而非抛异常");
    }

    @Test
    void retrieveShouldPropagateMilvusBusinessError() {
        // Milvus 以 HTTP 200 + 非零 code 返回业务错误，必须转为异常而非静默吞掉
        backend.stub("entities/search", "{\"code\":1100,\"message\":\"collection not loaded\"}");

        MilvusKnowledge knowledge = newKnowledge(0.50, "");
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> knowledge.retrieve("保湿"));

        assertTrue(ex.getMessage().contains("collection not loaded"),
                "异常信息应携带 Milvus 返回的 message，便于定位");
    }

    @Test
    void retrieveShouldRejectEmbeddingWithWrongDimension() {
        // 嵌入模型被换成不同维度时，必须立刻失败而不是写入脏向量
        backend.stubEmbeddingDimension(768);
        backend.stub("entities/search", "{\"code\":0,\"data\":[]}");

        MilvusKnowledge knowledge = newKnowledge(0.50, "");
        IllegalStateException ex = assertThrows(IllegalStateException.class,
                () -> knowledge.retrieve("保湿"));

        assertTrue(ex.getMessage().contains("dimension"), "应明确提示维度不匹配");
        assertTrue(backend.operations().isEmpty(), "维度校验失败时不应调用 Milvus");
    }

    // ── run：JSONL 校验、集合创建与写入 ──────────────────────────────────────

    @Test
    void runShouldCreateCollectionAndUpsertWhenCollectionAbsent() throws Exception {
        backend.stub("collections/has", "{\"code\":0,\"data\":{\"has\":false}}");

        Path corpus = writeCorpus("""
                {"id":"aad-dry-01","passage":"洗浴后趁皮肤湿润涂抹保湿霜。","source":"https://www.aad.org/a"}
                {"id":"fda-aha-05","passage":"果酸会增加皮肤对紫外线的敏感性。","source":"https://www.fda.gov/b"}
                """);

        newKnowledge(0.50, corpus.toString()).run();

        assertEquals(List.of("collections/has", "collections/create", "entities/upsert"), backend.operations(),
                "集合不存在时应先创建再写入");
    }

    @Test
    void runShouldSkipCreateWhenCollectionAlreadyExists() throws Exception {
        backend.stub("collections/has", "{\"code\":0,\"data\":{\"has\":true}}");

        Path corpus = writeCorpus(
                "{\"id\":\"aad-dry-01\",\"passage\":\"洗浴后趁皮肤湿润涂抹保湿霜。\",\"source\":\"https://www.aad.org/a\"}\n");

        newKnowledge(0.50, corpus.toString()).run();

        assertEquals(List.of("collections/has", "entities/upsert"), backend.operations(),
                "集合已存在时不应重复创建");
    }

    @Test
    void runShouldBeNoOpWhenImportFileNotConfigured() throws Exception {
        newKnowledge(0.50, "").run();

        assertTrue(backend.operations().isEmpty(), "未配置 import-file 时不应触碰 Milvus");
    }

    @Test
    void runShouldSkipBlankLinesInCorpus() throws Exception {
        backend.stub("collections/has", "{\"code\":0,\"data\":{\"has\":true}}");

        Path corpus = writeCorpus("""
                {"id":"aad-dry-01","passage":"洗浴后趁皮肤湿润涂抹保湿霜。","source":"https://www.aad.org/a"}

                {"id":"fda-aha-05","passage":"果酸会增加皮肤对紫外线的敏感性。","source":"https://www.fda.gov/b"}
                """);

        newKnowledge(0.50, corpus.toString()).run();

        assertEquals(List.of("collections/has", "entities/upsert"), backend.operations(),
                "空行应被跳过而不中断导入");
    }

    @Test
    void runShouldRejectInsecureSourceUrl() throws Exception {
        // 非 https 来源意味着资料不可信，必须在导入阶段拦截
        Path corpus = writeCorpus(
                "{\"id\":\"bad-source\",\"passage\":\"来源不可信的段落。\",\"source\":\"http://www.aad.org/a\"}\n");

        MilvusKnowledge knowledge = newKnowledge(0.50, corpus.toString());
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, knowledge::run);

        assertTrue(ex.getMessage().contains("bad-source"), "异常应指出具体是哪条记录非法");
        assertTrue(backend.operations().isEmpty(), "校验失败时不应写入任何数据");
    }

    @Test
    void runShouldRejectIllegalIdCharacters() throws Exception {
        Path corpus = writeCorpus(
                "{\"id\":\"非法 ID\",\"passage\":\"ID 含空格与中文的段落。\",\"source\":\"https://www.aad.org/a\"}\n");

        MilvusKnowledge knowledge = newKnowledge(0.50, corpus.toString());

        assertThrows(IllegalArgumentException.class, knowledge::run);
        assertTrue(backend.operations().isEmpty());
    }

    @Test
    void runShouldRejectBlankPassage() throws Exception {
        // 正文被清洗成空串的记录会污染检索结果，必须拦截
        Path corpus = writeCorpus(
                "{\"id\":\"blank-passage\",\"passage\":\"   \",\"source\":\"https://www.aad.org/a\"}\n");

        MilvusKnowledge knowledge = newKnowledge(0.50, corpus.toString());

        assertThrows(IllegalArgumentException.class, knowledge::run);
        assertTrue(backend.operations().isEmpty());
    }

    @Test
    void runShouldRejectEmptyCorpus() throws Exception {
        Path corpus = writeCorpus("\n   \n");

        MilvusKnowledge knowledge = newKnowledge(0.50, corpus.toString());

        assertThrows(IllegalArgumentException.class, knowledge::run,
                "空语料会让 RAG 静默失效，必须快速失败");
        assertTrue(backend.operations().isEmpty());
    }

    @Test
    void runShouldDeduplicateIdenticalPassagesUnderDifferentIds() throws Exception {
        backend.stub("collections/has", "{\"code\":0,\"data\":{\"has\":true}}");

        // 同一原文被爬虫在两个页面各抓到一次，只应入库一条
        Path corpus = writeCorpus("""
                {"id":"aad-dry-01","passage":"洗浴后趁皮肤湿润涂抹保湿霜。","source":"https://www.aad.org/a"}
                {"id":"aad-dry-99","passage":"洗浴后趁皮肤湿润涂抹保湿霜。","source":"https://www.aad.org/a"}
                """);

        newKnowledge(0.50, corpus.toString()).run();

        String upsertBody = backend.requestBodies().get(backend.operations().indexOf("entities/upsert"));
        JsonNode rows = mapper.readTree(upsertBody).required("data");
        assertEquals(1, rows.size(), "内容与来源完全相同的段落应只保留一条");
        assertEquals("aad-dry-01", rows.get(0).required("id").asText(), "按 ID 字典序保留首条");
    }

    @Test
    void runShouldAcceptExactDuplicateLinesWithSameId() throws Exception {
        backend.stub("collections/has", "{\"code\":0,\"data\":{\"has\":true}}");

        // 同 ID 且内容完全一致属于重复行，应幂等通过
        String line = "{\"id\":\"aad-dry-01\",\"passage\":\"洗浴后趁皮肤湿润涂抹保湿霜。\",\"source\":\"https://www.aad.org/a\"}\n";
        Path corpus = writeCorpus(line + line);

        newKnowledge(0.50, corpus.toString()).run();

        String upsertBody = backend.requestBodies().get(backend.operations().indexOf("entities/upsert"));
        assertEquals(1, mapper.readTree(upsertBody).required("data").size());
    }

    @Test
    void runShouldRejectConflictingContentUnderSameId() throws Exception {
        // 同一 ID 对应两段不同正文，说明语料被污染，必须拒绝
        Path corpus = writeCorpus("""
                {"id":"aad-dry-01","passage":"洗浴后趁皮肤湿润涂抹保湿霜。","source":"https://www.aad.org/a"}
                {"id":"aad-dry-01","passage":"另一段完全不同的正文。","source":"https://www.aad.org/a"}
                """);

        MilvusKnowledge knowledge = newKnowledge(0.50, corpus.toString());
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, knowledge::run);

        assertTrue(ex.getMessage().contains("Conflicting"), "应明确提示 ID 冲突");
        assertTrue(backend.operations().isEmpty());
    }

    @Test
    void runShouldNormalizeWhitespaceBeforeIndexing() throws Exception {
        backend.stub("collections/has", "{\"code\":0,\"data\":{\"has\":true}}");

        // 正文含换行、全角空格与首尾空白，入库前应归一化为单个半角空格
        Path corpus = writeCorpus(
                "{\"id\":\"ws-01\",\"passage\":\"  洗浴后\\n趁皮肤\\u3000湿润涂抹保湿霜。  \",\"source\":\"https://www.aad.org/a\"}\n");

        newKnowledge(0.50, corpus.toString()).run();

        String upsertBody = backend.requestBodies().get(backend.operations().indexOf("entities/upsert"));
        JsonNode row = mapper.readTree(upsertBody).required("data").get(0);
        assertEquals("洗浴后 趁皮肤 湿润涂抹保湿霜。", row.required("passage").asText());
        assertEquals(1024, row.required("vector").size(), "写入的向量维度必须与集合一致");
    }

    // ── 辅助方法 ─────────────────────────────────────────────────────────────

    private MilvusKnowledge newKnowledge(double threshold, String importFile) {
        LlmProperties llm = new LlmProperties();
        llm.setBaseUrl(backend.baseUrl());
        llm.setApiKey("test-key");
        return new MilvusKnowledge(llm, mapper, backend.baseUrl(), COLLECTION, threshold, importFile);
    }

    private Path writeCorpus(String content) throws IOException {
        Path file = Files.createTempFile("skincare-corpus-", ".jsonl");
        Files.writeString(file, content);
        file.toFile().deleteOnExit();
        return file;
    }
}
