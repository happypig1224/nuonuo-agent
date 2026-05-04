package com.nuonuo.chat.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nuonuo.chat.entity.ChatMessageEntity;
import com.nuonuo.chat.mapper.ChatMessageMapper;
import com.nuonuo.common.config.LlmProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link EpisodicMemory} 契约层集成测试。
 *
 * <p>Milvus 与嵌入服务由 {@link FakeVectorBackend} 模拟，MySQL 源消息表由 Mockito 桩替代。
 * 重点覆盖三类风险：
 * <ul>
 *   <li>写入过滤：问句、否定句、无主语、超长文本不得被记成用户的皮肤事件；</li>
 *   <li>用户隔离：检索过滤条件必须绑定 userId，且对注入字符做转义；</li>
 *   <li>防幻觉：向量命中必须与 MySQL 源消息逐字一致才可注入提示词。</li>
 * </ul>
 */
class EpisodicMemoryTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final String HAS_TRUE = "{\"code\":0,\"data\":{\"has\":true}}";

    private FakeVectorBackend backend;
    private ChatMessageMapper messageMapper;
    private EpisodicMemory memory;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() throws IOException {
        backend = FakeVectorBackend.start();
        backend.stub("collections/has", HAS_TRUE);
        messageMapper = mock(ChatMessageMapper.class);

        LlmProperties llm = new LlmProperties();
        llm.setBaseUrl(backend.baseUrl());
        llm.setApiKey("test-key");
        MilvusKnowledge milvus = new MilvusKnowledge(llm, mapper, backend.baseUrl(), "unused", 0.5, "");
        memory = new EpisodicMemory(milvus, messageMapper, mapper);
    }

    @AfterEach
    void tearDown() {
        backend.stop();
    }

    // ── record：事件分类 ─────────────────────────────────────────────────────

    @ParameterizedTest(name = "[{index}] {0} -> {1}")
    @CsvSource({
            "我上周去海边晒伤了，脸上一直发烫, SUNBURN",
            "我脖子晒红了一大片,                SUNBURN",
            "我这两天下巴爆痘特别严重,          ACNE_OUTBREAK",
            "我换季后额头开始长痘,              ACNE_OUTBREAK",
            "我用了新面霜之后脸颊刺痛,          PRODUCT_INTOLERANCE",
            "我对这款精华有点不耐受,            PRODUCT_INTOLERANCE"
    })
    void recordShouldClassifyEventType(String content, String expectedType) throws Exception {
        memory.record(message("msg-1", "u-alice", content));

        JsonNode row = singleUpsertedRow();
        assertEquals(expectedType, row.required("event_type").asText());
        assertEquals("u-alice", row.required("user_id").asText());
        assertEquals("msg-1", row.required("source_message_id").asText());
        assertEquals(content, row.required("event_summary").asText(), "事件摘要必须保留用户原话");
        assertEquals(1024, row.required("vector").size());
    }

    // ── record：写入过滤 ─────────────────────────────────────────────────────

    @ParameterizedTest(name = "[{index}] {0}")
    @ValueSource(strings = {
            "我晒伤了怎么办？",                // 问句：咨询不等于经历
            "如果我晒伤了应该涂什么",          // 假设语气
            "我这次去海边没晒伤",              // 否定句
            "我最近一直没爆痘",                // 否定句
            "朋友去海边晒伤了",                // 无第一人称主语，不是用户本人的事件
            "我今天心情很好"                   // 无可识别的皮肤事件
    })
    void recordShouldIgnoreNonEventMessages(String content) throws Exception {
        memory.record(message("msg-x", "u-alice", content));

        assertTrue(backend.operations().isEmpty(), "非用户亲历事件不应触发任何 Milvus 调用");
    }

    @Test
    void recordShouldIgnoreMessageExceedingSchemaLimit() throws Exception {
        // event_summary 字段 max_length=1024 字节，超长写入会被 Milvus 拒绝，应提前跳过
        String oversized = "我晒伤了" + "很".repeat(400);

        memory.record(message("msg-long", "u-alice", oversized));

        assertTrue(backend.operations().isEmpty());
    }

    // ── record：发生时间解析 ─────────────────────────────────────────────────

    @Test
    void recordShouldResolveYesterdayToStartOfPreviousDay() throws Exception {
        memory.record(message("msg-y", "u-alice", "我昨天在海边晒伤了"));

        long expected = LocalDate.now(ZONE).minusDays(1).atStartOfDay(ZONE).toInstant().toEpochMilli();
        assertEquals(expected, singleUpsertedRow().required("occurred_at").asLong());
    }

    @Test
    void recordShouldResolveTodayToStartOfCurrentDay() throws Exception {
        memory.record(message("msg-t", "u-alice", "我今天下巴爆痘了"));

        long expected = LocalDate.now(ZONE).atStartOfDay(ZONE).toInstant().toEpochMilli();
        assertEquals(expected, singleUpsertedRow().required("occurred_at").asLong());
    }

    @Test
    void recordShouldLeaveOccurredAtZeroWhenTimeUnspecified() throws Exception {
        memory.record(message("msg-u", "u-alice", "我额头长痘了"));

        assertEquals(0L, singleUpsertedRow().required("occurred_at").asLong(), "未提及时间时以 0 表示未知");
    }

    // ── ensureCollection：集合初始化 ─────────────────────────────────────────

    @Test
    void shouldCreateCollectionFromSchemaWhenAbsent() throws Exception {
        backend.stub("collections/has", "{\"code\":0,\"data\":{\"has\":false}}");

        memory.record(message("msg-1", "u-alice", "我晒伤了"));

        assertEquals(List.of("collections/has", "collections/create", "entities/upsert"), backend.operations());
        JsonNode createBody = mapper.readTree(backend.requestBodies().get(1));
        assertEquals("user_episodic_memory", createBody.required("collectionName").asText());
        assertTrue(createBody.required("schema").required("fields").isArray(), "应携带 classpath 中的 schema 定义");
        assertTrue(createBody.required("indexParams").isArray(), "应携带 HNSW 与 user_id 倒排索引定义");
    }

    @Test
    void shouldCheckCollectionOnlyOnceAcrossCalls() throws Exception {
        memory.record(message("msg-1", "u-alice", "我晒伤了"));
        memory.record(message("msg-2", "u-alice", "我爆痘了"));

        long hasCalls = backend.operations().stream().filter("collections/has"::equals).count();
        assertEquals(1, hasCalls, "集合存在性检查应在首次调用后缓存");
    }

    // ── recall：触发条件 ─────────────────────────────────────────────────────

    @Test
    void recallShouldSkipWhenQuestionLacksHistoricalCue() throws Exception {
        List<String> events = memory.recall("u-alice", "敏感肌适合用什么洗面奶");

        assertTrue(events.isEmpty());
        assertTrue(backend.operations().isEmpty(), "非回忆类问题不应发起向量检索");
    }

    // ── recall：用户隔离 ─────────────────────────────────────────────────────

    @Test
    void recallShouldScopeSearchToCurrentUser() throws Exception {
        backend.stub("entities/search", "{\"code\":0,\"data\":[]}");

        memory.recall("u-alice", "我上次晒伤是怎么处理的");

        assertEquals("user_id == \"u-alice\"", searchFilter());
    }

    @Test
    void recallShouldEscapeUserIdToPreventFilterInjection() throws Exception {
        backend.stub("entities/search", "{\"code\":0,\"data\":[]}");

        // 恶意 userId 试图闭合引号并追加 or 条件，读取全部用户数据
        String malicious = "x\" or user_id != \"";
        memory.recall(malicious, "我之前爆痘的时候用了什么");

        String filter = searchFilter();
        assertEquals("user_id == \"x\\\" or user_id != \\\"\"", filter,
                "引号必须被 JSON 转义，整个 userId 只能作为一个字符串字面量");
    }

    // ── recall：防幻觉校验 ───────────────────────────────────────────────────

    @Test
    void recallShouldReturnEventVerifiedAgainstSourceMessage() throws Exception {
        backend.stub("entities/search", """
                {"code":0,"data":[
                  {"distance":0.88,"source_message_id":"msg-1","event_summary":"我昨天在海边晒伤了"}
                ]}""");
        when(messageMapper.selectOne(any())).thenReturn(message("msg-1", "u-alice", "我昨天在海边晒伤了"));

        List<String> events = memory.recall("u-alice", "还记得我上次晒伤吗");

        assertEquals(List.of("我昨天在海边晒伤了"), events);
    }

    @Test
    void recallShouldDropHitBelowSimilarityThreshold() throws Exception {
        backend.stub("entities/search", """
                {"code":0,"data":[
                  {"distance":0.42,"source_message_id":"msg-1","event_summary":"我额头长痘了"}
                ]}""");

        List<String> events = memory.recall("u-alice", "我之前晒伤用的什么");

        assertTrue(events.isEmpty());
        verify(messageMapper, never()).selectOne(any());
    }

    @Test
    void recallShouldDropHitWhenSourceMessageDeleted() throws Exception {
        // 用户已删除原消息（或账号注销），向量残留不得继续被引用
        backend.stub("entities/search", """
                {"code":0,"data":[
                  {"distance":0.90,"source_message_id":"msg-gone","event_summary":"我晒伤了"}
                ]}""");
        when(messageMapper.selectOne(any())).thenReturn(null);

        List<String> events = memory.recall("u-alice", "我上次晒伤怎么样了");

        assertTrue(events.isEmpty());
    }

    @Test
    void recallShouldDropHitWhenSummaryDiffersFromSource() throws Exception {
        // 向量库内容被篡改或与源记录漂移，以 MySQL 为准拒绝注入
        backend.stub("entities/search", """
                {"code":0,"data":[
                  {"distance":0.90,"source_message_id":"msg-1","event_summary":"我对视黄醇严重过敏"}
                ]}""");
        when(messageMapper.selectOne(any())).thenReturn(message("msg-1", "u-alice", "我晒伤了"));

        List<String> events = memory.recall("u-alice", "我之前过敏过吗");

        assertTrue(events.isEmpty(), "摘要与源消息不一致时不得注入提示词");
    }

    // ── 辅助方法 ─────────────────────────────────────────────────────────────

    private static ChatMessageEntity message(String messageId, String userId, String content) {
        ChatMessageEntity entity = new ChatMessageEntity();
        entity.setMessageId(messageId);
        entity.setUserId(userId);
        entity.setSessionId("s-test");
        entity.setRole("user");
        entity.setContent(content);
        return entity;
    }

    private JsonNode singleUpsertedRow() throws IOException {
        int index = backend.operations().indexOf("entities/upsert");
        assertTrue(index >= 0, "预期发生 upsert 写入");
        JsonNode rows = mapper.readTree(backend.requestBodies().get(index)).required("data");
        assertEquals(1, rows.size());
        return rows.get(0);
    }

    private String searchFilter() throws IOException {
        int index = backend.operations().indexOf("entities/search");
        assertTrue(index >= 0, "预期发生向量检索");
        return mapper.readTree(backend.requestBodies().get(index)).required("filter").asText();
    }
}
