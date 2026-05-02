package com.nuonuo.chat.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nuonuo.chat.entity.ChatMessageEntity;
import com.nuonuo.chat.mapper.ChatMessageMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Component
class EpisodicMemory {
    private static final String COLLECTION = "user_episodic_memory";
    private static final Pattern QUESTION = Pattern.compile("[?？]|怎么|怎么办|什么|是否|会不会|假如|如果|假设");
    private static final Pattern NEGATION = Pattern.compile("没有|并未|没出现|没发生|没晒伤|没爆痘");
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private final MilvusKnowledge milvus;
    private final ChatMessageMapper messages;
    private final ObjectMapper mapper;
    private boolean initialized;

    EpisodicMemory(MilvusKnowledge milvus, ChatMessageMapper messages, ObjectMapper mapper) {
        this.milvus = milvus;
        this.messages = messages;
        this.mapper = mapper;
    }

    synchronized void ensureCollection() throws Exception {
        if (initialized) return;
        if (!milvus.call(COLLECTION, "collections/has", Map.of()).required("has").asBoolean()) {
            try (var stream = new ClassPathResource("/knowledge/episodic-schema.json", getClass()).getInputStream()) {
                JsonNode spec = mapper.readTree(stream);
                milvus.call(COLLECTION, "collections/create", Map.of("schema", spec.required("schema"),
                        "indexParams", spec.required("indexParams")));
            }
        }
        initialized = true;
    }

    void record(ChatMessageEntity message) throws Exception {
        String text = message.getContent();
        if (!text.contains("我") || text.getBytes(StandardCharsets.UTF_8).length > 1024
                || QUESTION.matcher(text).find() || NEGATION.matcher(text).find()) return;
        String type;
        if (text.contains("晒伤") || text.contains("晒红")) type = "SUNBURN";
        else if (text.contains("爆痘") || text.contains("长痘")) type = "ACNE_OUTBREAK";
        else if (text.contains("不耐受") || text.contains("刺痛")) type = "PRODUCT_INTOLERANCE";
        else return;
        ensureCollection();
        long occurred = 0;
        LocalDate today = LocalDate.now(ZONE);
        if (text.contains("昨天")) occurred = today.minusDays(1).atStartOfDay(ZONE).toInstant().toEpochMilli();
        else if (text.contains("今天")) occurred = today.atStartOfDay(ZONE).toInstant().toEpochMilli();
        var row = Map.of("source_message_id", message.getMessageId(), "user_id", message.getUserId(),
                "session_id", message.getSessionId(), "event_type", type, "event_summary", text,
                "occurred_at", occurred, "vector", milvus.vector(text));
        milvus.call(COLLECTION, "entities/upsert", Map.of("data", List.of(row)));
    }

    List<String> recall(String userId, String question) throws Exception {
        if (!Pattern.compile("上次|之前|以前|还记得|那次|当时|过去").matcher(question).find()) return List.of();
        ensureCollection();
        String filter = "user_id == " + mapper.writeValueAsString(userId);
        var hits = milvus.call(COLLECTION, "entities/search", Map.of("data", List.of(milvus.vector(question)),
                "filter", filter, "limit", 3, "consistencyLevel", "Strong", "annsField", "vector",
                "outputFields", List.of("event_summary", "source_message_id")));
        var result = new ArrayList<String>();
        for (JsonNode hit : hits) {
            if (hit.required("distance").asDouble() < 0.5) continue;
            String id = hit.required("source_message_id").asText();
            var source = messages.selectOne(new LambdaQueryWrapper<ChatMessageEntity>()
                    .eq(ChatMessageEntity::getMessageId, id).eq(ChatMessageEntity::getUserId, userId)
                    .eq(ChatMessageEntity::getRole, "user"));
            if (source != null && source.getContent().equals(hit.required("event_summary").asText())) {
                result.add(source.getContent());
            }
        }
        return result;
    }
}
