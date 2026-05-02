package com.nuonuo.chat.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nuonuo.chat.dto.ChatHistoryItem;
import com.nuonuo.chat.dto.ChatStreamRequest;
import com.nuonuo.chat.entity.ChatMessageEntity;
import com.nuonuo.chat.mapper.ChatMessageMapper;
import com.nuonuo.chat.service.ChatService;
import com.nuonuo.chat.service.SessionContextService;
import com.nuonuo.common.utils.LlmClient;
import com.nuonuo.ingredient.dto.IngredientCheckResponse;
import com.nuonuo.ingredient.service.IngredientCheckService;
import com.nuonuo.media.service.MediaAssetService;
import com.nuonuo.memory.dto.MemoryItemResponse;
import com.nuonuo.memory.service.MemoryService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * 多模态对话核心编排实现：
 * 请求承接 -> 记忆与成分四层防御上下文注入 -> 提示词组装（XML） -> 调用 LlmClient -> SSE 响应
 */
@Service
public class ChatServiceImpl implements ChatService {

    private static final Logger log = LoggerFactory.getLogger(ChatServiceImpl.class);
    private static final String CHAT_SYSTEM_PROMPT_ID = "chat.system";
    private static final java.util.concurrent.ExecutorService CHAT_EXECUTOR =
            new java.util.concurrent.ThreadPoolExecutor(
                    16,
                    64,
                    60L,
                    java.util.concurrent.TimeUnit.SECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<>(200),
                    r -> {
                        Thread t = new Thread(r, "nuonuo-chat-worker");
                        t.setDaemon(true);
                        return t;
                    },
                    new java.util.concurrent.ThreadPoolExecutor.AbortPolicy()
            );

    private final LlmClient llmClient;
    private final MediaAssetService mediaAssetService;
    private final ChatMessageMapper chatMessageMapper;
    private final ObjectMapper objectMapper;
    private final MemoryService memoryService;
    private final IngredientCheckService ingredientCheckService;
    private final SessionContextService sessionContextService;
    private final MilvusKnowledge knowledge;
    private final EpisodicMemory episodes;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MeterRegistry meterRegistry;

    public ChatServiceImpl(
            LlmClient llmClient,
            MediaAssetService mediaAssetService,
            ChatMessageMapper chatMessageMapper,
            ObjectMapper objectMapper,
            MemoryService memoryService,
            IngredientCheckService ingredientCheckService,
            SessionContextService sessionContextService, MilvusKnowledge knowledge, EpisodicMemory episodes) {
        this.episodes = episodes;
        this.knowledge = knowledge;
        this.llmClient = llmClient;
        this.mediaAssetService = mediaAssetService;
        this.chatMessageMapper = chatMessageMapper;
        this.objectMapper = objectMapper;
        this.memoryService = memoryService;
        this.ingredientCheckService = ingredientCheckService;
        this.sessionContextService = sessionContextService;
    }

    @Override
    public List<ChatHistoryItem> getHistory(String userId, String sessionId) {
        List<ChatMessageEntity> list = chatMessageMapper.selectList(
                new LambdaQueryWrapper<ChatMessageEntity>()
                        .eq(ChatMessageEntity::getUserId, userId)
                        .eq(ChatMessageEntity::getSessionId, sessionId)
                        .orderByAsc(ChatMessageEntity::getGmtCreate)
                        .orderByAsc(ChatMessageEntity::getId)
        );
        return list.stream()
                .map(e -> new ChatHistoryItem(e.getMessageId(), e.getRole(), e.getContent(), e.getGmtCreate()))
                .toList();
    }

    @Override
    public SseEmitter streamChat(String userId, ChatStreamRequest request) {
        SseEmitter emitter = new SseEmitter(60_000L);
        emitter.onTimeout(() -> {
            log.warn("SSE timeout for userId={}, sessionId={}", userId, request.getSessionId());
            emitter.complete();
        });
        emitter.onError(ex -> log.warn("SSE error for userId={}, sessionId={}", userId, request.getSessionId(), ex));

        // 异步解耦：原始图片/语音上传对象存储并落库，不阻塞主链路 SSE 响应
        mediaAssetService.persistAsync(userId, request.getSessionId(), "IMAGE", request.getImageTag(), request.getImageBase64(), "png");
        mediaAssetService.persistAsync(userId, request.getSessionId(), "AUDIO", "voice", request.getAudioBase64(), request.getAudioFormat());

        CompletableFuture.runAsync(() -> {
            java.util.concurrent.atomic.AtomicBoolean terminalSent = new java.util.concurrent.atomic.AtomicBoolean(false);
            try {
                // 1. 拉取用户活跃记忆与成分四层防御校验
                List<MemoryItemResponse> memories = safeListMemories(userId);
                IngredientCheckOutcome checkOutcome = safeCheckIngredients(userId, request.getSessionId(), request.getPrompt());
                IngredientCheckResponse checkResult = checkOutcome.getResponse();
                boolean checkUnavailable = checkOutcome.isUnavailable();
                boolean hasConflict = checkResult != null && checkResult.getConflicts() != null && !checkResult.getConflicts().isEmpty();
                boolean strictBlocked = hasStrictConflict(checkResult);

                // 2. 推送初始情绪状态与成分冲突预警卡片
                sendEvent(emitter, "emotion", Map.of("emotion", (hasConflict || checkUnavailable) ? "ALERT" : "NORMAL"));
                if (hasConflict) {
                    emitWarningCard(emitter, checkResult);
                }

                StringBuilder replyBuilder = new StringBuilder();
                if (strictBlocked) {
                    // 01: 严格禁用由服务端直接输出核准结论，不调用模型、RAG 与流程卡
                    String deterministicReply = buildStrictConflictReply(request.getPrompt(), checkResult);
                    replyBuilder.append(deterministicReply);
                    sendEvent(emitter, "delta", Map.of("content", deterministicReply));
                } else {
                    // 3. 结构化用户输入（注入记忆、受控规则上下文与 L3 保守护栏）
                    String structuredUserPrompt = buildStructuredPrompt(userId, request, memories, checkResult, checkUnavailable);

                    // 4. 调用 LlmClient（含 XML 提示词加载、指数退避+抖动重试、备用模型兜底）
                    long llmStartNanos = System.nanoTime();
                    String llmOutcome = "success";
                    try {
                        if (llmClient.isConfigured()) {
                            llmClient.streamChat(
                                    CHAT_SYSTEM_PROMPT_ID,
                                    structuredUserPrompt,
                                    request.getImageBase64(),
                                    request.getAudioBase64(),
                                    request.getAudioFormat(),
                                    chunk -> {
                                        replyBuilder.append(chunk);
                                        try {
                                            sendEvent(emitter, "delta", Map.of("content", chunk));
                                        } catch (IOException e) {
                                            throw new RuntimeException("SSE send failed", e);
                                        }
                                    });
                        } else {
                            llmOutcome = "fallback";
                            streamFallbackReply(emitter, request);
                        }
                    } catch (Exception llmEx) {
                        llmOutcome = "error";
                        throw llmEx;
                    } finally {
                        if (meterRegistry != null) {
                            Timer.builder("nuonuo.llm.call.duration")
                                    .tag("outcome", llmOutcome)
                                    .register(meterRegistry)
                                    .record(System.nanoTime() - llmStartNanos, java.util.concurrent.TimeUnit.NANOSECONDS);
                        }
                    }
                }

                // 5. 记忆自动提取、护肤流程卡片与持久化
                safeExtractAndEmitMemories(emitter, userId, request.getPrompt());
                if (!strictBlocked && !checkUnavailable) {
                    safeEmitRoutineCard(emitter, request.getPrompt(), memories);
                }

                // 13: 持久化成功后再发送 done 确认聊天完成
                String finalReply = replyBuilder.toString();
                if (StringUtils.hasText(request.getPrompt()) || StringUtils.hasText(finalReply)) {
                    persistMessagePair(userId, request.getSessionId(),
                            request.getPrompt() != null ? request.getPrompt().trim() : "",
                            finalReply);
                    if (StringUtils.hasText(finalReply) && sessionContextService != null) {
                        CompletableFuture.runAsync(() ->
                                sessionContextService.appendAndCompress(contextKey(userId, request.getSessionId()), request.getPrompt().trim(), finalReply),
                                CHAT_EXECUTOR);
                    }
                }

                if (terminalSent.compareAndSet(false, true)) {
                    sendEvent(emitter, "emotion", Map.of("emotion", hasConflict ? "CONCERNED" : "CELEBRATE"));
                    sendEvent(emitter, "done", Map.of("sessionId", request.getSessionId()));
                    emitter.complete();
                }
            } catch (Exception ex) {
                log.error("SSE chat stream failed for userId={}, sessionId={}", userId, request.getSessionId(), ex);
                if (terminalSent.compareAndSet(false, true)) {
                    try {
                        sendEvent(emitter, "error", Map.of("message", "小糯刚才开小差了，请稍后再试"));
                    } catch (IOException ignored) {
                        // 连接已断开时忽略二次发送异常
                    }
                    emitter.completeWithError(ex);
                }
            }
        }, CHAT_EXECUTOR).exceptionally(failure -> {
            log.error("Chat worker failed", failure);
            emitter.completeWithError(failure);
            return null;
        });

        return emitter;
    }

    private void safeEmitRoutineCard(SseEmitter emitter, String prompt, List<MemoryItemResponse> memories) {
        if (!StringUtils.hasText(prompt)) {
            return;
        }
        String lower = prompt.toLowerCase();
        boolean isRoutineQuery = lower.contains("流程") || lower.contains("早晚")
                || lower.contains("顺序") || lower.contains("routine") || lower.contains("搭配");
        if (!isRoutineQuery) {
            return;
        }
        try {
            boolean isSensitive = memories != null && memories.stream()
                    .anyMatch(m -> m.getProfileValue() != null && m.getProfileValue().contains("敏"));
            String badge = isSensitive ? "温和修护版" : "日常精简版";
            List<Map<String, String>> amSteps = List.of(
                    Map.of("step", "1", "name", "温水/氨基酸洁面", "note", "避免过度清洁"),
                    Map.of("step", "2", "name", "保湿修护精华", "note", isSensitive ? "神经酰胺/B5 优先" : "透明质酸补水"),
                    Map.of("step", "3", "name", "防晒霜", "note", "SPF30+ PA+++ 足量涂抹")
            );
            List<Map<String, String>> pmSteps = List.of(
                    Map.of("step", "1", "name", "温和卸妆洁面", "note", "彻底清洁防晒"),
                    Map.of("step", "2", "name", "修护/抗老精华", "note", isSensitive ? "低浓度温和建立耐受" : "按肤质需求选择"),
                    Map.of("step", "3", "name", "保湿面霜", "note", "锁水修护屏障")
            );
            sendEvent(emitter, "routine_card", Map.of(
                    "title", "小糯为你定制的早晚护肤流程",
                    "badge", badge,
                    "amSteps", amSteps,
                    "pmSteps", pmSteps
            ));
        } catch (Exception ex) {
            log.warn("Failed to emit routine_card", ex);
        }
    }

    private void safeExtractAndEmitMemories(SseEmitter emitter, String userId, String prompt) {
        try {
            List<MemoryItemResponse> extracted = memoryService.extractAndUpsert(userId, prompt);
            if (extracted != null) {
                for (MemoryItemResponse item : extracted) {
                    sendEvent(emitter, "memory_extracted", item);
                }
            }
        } catch (Exception ex) {
            log.warn("Failed to extract or emit memories for userId={}", userId, ex);
        }
    }

    private List<MemoryItemResponse> safeListMemories(String userId) {
        try {
            List<MemoryItemResponse> result = memoryService.listActiveMemories(userId);
            return result != null ? result : List.of();
        } catch (Exception ex) {
            log.warn("Failed to load active memories for userId={}", userId, ex);
            return List.of();
        }
    }

    private IngredientCheckOutcome safeCheckIngredients(String userId, String sessionId, String prompt) {
        try {
            return IngredientCheckOutcome.available(ingredientCheckService.check(userId, sessionId, prompt));
        } catch (Exception ex) {
            log.warn("Failed to check ingredients for userId={}, sessionId={}", userId, sessionId, ex);
            return IngredientCheckOutcome.unavailable();
        }
    }

    private boolean hasStrictConflict(IngredientCheckResponse checkResult) {
        if (checkResult == null || checkResult.getConflicts() == null) {
            return false;
        }
        return checkResult.getConflicts().stream()
                .anyMatch(c -> "STRICT_FORBID".equalsIgnoreCase(c.getConflictLevel())
                        || "FORBIDDEN".equalsIgnoreCase(c.getConflictLevel())
                        || "HIGH".equalsIgnoreCase(c.getConflictLevel()));
    }

    private String buildStrictConflictReply(String prompt, IngredientCheckResponse checkResult) {
        StringBuilder sb = new StringBuilder();
        sb.append("小糯检测到以下成分存在明确配伍禁忌，请勿同时叠加使用：\n");
        for (IngredientCheckResponse.ConflictDetail conflict : checkResult.getConflicts()) {
            sb.append("• ").append(conflict.getPair())
                    .append("（").append(conflict.getConflictLevel()).append("）：")
                    .append(conflict.getRiskMechanism())
                    .append(" 建议：").append(conflict.getHandlingAdvice())
                    .append("\n");
        }
        if (StringUtils.hasText(prompt) && (prompt.contains("溃烂") || prompt.contains("渗液")
                || prompt.contains("剧痛") || prompt.contains("红肿") || prompt.contains("严重"))) {
            sb.append("\n若当前皮肤已出现明显不适或严重皮损，请立即停用相关产品，并请前往正规医院皮肤科面诊。");
        }
        return sb.toString().trim();
    }

    private void emitWarningCard(SseEmitter emitter, IngredientCheckResponse checkResult) throws IOException {
        IngredientCheckResponse.ConflictDetail topConflict = checkResult.getConflicts().get(0);
        sendEvent(emitter, "warning_card", Map.of(
                "level", topConflict.getConflictLevel(),
                "title", "成分配伍禁忌提醒：" + topConflict.getPair(),
                "reason", topConflict.getRiskMechanism(),
                "suggestion", topConflict.getHandlingAdvice(),
                "ingredients", checkResult.getMatchedIngredients() != null ? checkResult.getMatchedIngredients() : List.of()
        ));
    }

    private static String contextKey(String userId, String sessionId) {
        return userId.length() + ":" + userId + ":" + sessionId;
    }

    private String buildStructuredPrompt(String userId,
            ChatStreamRequest request,
            List<MemoryItemResponse> memories,
            IngredientCheckResponse checkResult,
            boolean checkUnavailable) {
        StringBuilder sb = new StringBuilder();
        if (memories != null && !memories.isEmpty()) {
            String memorySummary = memories.stream()
                    .map(m -> m.getProfileKey() + ": " + m.getProfileValue())
                    .collect(Collectors.joining("；"));
            sb.append("【用户护肤档案】\n").append(memorySummary).append("\n\n");
        }
        if (checkUnavailable) {
            sb.append("【成分安全护栏】\n成分配伍检查服务当前不可用，请保持保守回答，不要推荐任何活性成分叠加或搭配方案。\n\n");
        } else if (checkResult != null && checkResult.getConflicts() != null && !checkResult.getConflicts().isEmpty()) {
            sb.append("【成分安全护栏】\n");
            for (IngredientCheckResponse.ConflictDetail conflict : checkResult.getConflicts()) {
                sb.append("- ").append(conflict.getPair())
                        .append("[").append(conflict.getConflictLevel()).append("]: ")
                        .append(conflict.getRiskMechanism())
                        .append(" 处置建议：").append(conflict.getHandlingAdvice()).append("\n");
            }
            sb.append("\n");
        } else if (checkResult != null && StringUtils.hasText(checkResult.getGuardNotice())) {
            sb.append("【成分安全护栏】\n").append(checkResult.getGuardNotice()).append("\n\n");
        }
        if (sessionContextService != null) {
            String shortTermContext = sessionContextService.buildShortTermContext(contextKey(userId, request.getSessionId()));
            if (StringUtils.hasText(shortTermContext)) {
                sb.append(shortTermContext);
            }
        }
        try {
            for (String event : episodes.recall(userId, request.getPrompt())) {
                sb.append("【历史护肤事件（用户自述）】\n").append(event).append("\n\n");
            }
        } catch (Exception ex) {
            log.warn("Episodic recall unavailable", ex);
        }
        if (llmClient.isConfigured()) {
            try {
                for (MilvusKnowledge.Passage entry : knowledge.retrieve(request.getPrompt())) {
                    sb.append("【护肤参考资料 ").append(entry.id()).append("】\n")
                            .append(entry.passage()).append("\n来源：").append(entry.source()).append("\n\n");
                    log.debug("Retrieved skincare passage {}", entry.id());
                }
            } catch (Exception ex) {
                log.warn("Knowledge retrieval unavailable", ex);
            }
        }
        sb.append("【用户问题】\n").append(request.getPrompt().trim());
        if (StringUtils.hasText(request.getImageFileId())) {
            sb.append("\n\n【附带图片】\n")
              .append("fileId: ").append(request.getImageFileId());
            if (StringUtils.hasText(request.getImageTag())) {
                sb.append(", 场景标签: ").append(request.getImageTag());
            }
        }
        return sb.toString();
    }

    private void streamFallbackReply(SseEmitter emitter, ChatStreamRequest request) throws IOException, InterruptedException {
        String reply = "收到你的问题啦：「" + request.getPrompt().trim() + "」。"
                + (StringUtils.hasText(request.getImageFileId())
                        ? "我也看到你附带了图片（" + request.getImageFileId() + "）。"
                        : "")
                + "当前模型接口尚未配置 API Key，已为你跑通请求承接、XML 提示词加载与 SSE 流式响应链路。";

        int chunkSize = 8;
        for (int i = 0; i < reply.length(); i += chunkSize) {
            String chunk = reply.substring(i, Math.min(i + chunkSize, reply.length()));
            sendEvent(emitter, "delta", Map.of("content", chunk));
            Thread.sleep(20);
        }
    }

    private void saveMessageAsync(String userId, String sessionId, String role, String content) {
        CompletableFuture.runAsync(() -> {
            java.util.concurrent.atomic.AtomicBoolean terminalSent = new java.util.concurrent.atomic.AtomicBoolean(false);
            try {
                ChatMessageEntity entity = new ChatMessageEntity();
                entity.setMessageId("msg_" + UUID.randomUUID().toString().replace("-", ""));
                entity.setUserId(userId);
                entity.setSessionId(sessionId);
                entity.setRole(role);
                entity.setContent(content);
                chatMessageMapper.insert(entity);
                if ("user".equals(role)) {
                    try {
                        episodes.record(entity);
                    } catch (Exception ex) {
                        log.warn("Failed to index event for source message {}", entity.getMessageId(), ex);
                    }
                }
            } catch (Exception ex) {
                log.warn("Async save chat_message failed: userId={}, sessionId={}, role={}", userId, sessionId, role, ex);
            }
        });
    }

    private void persistMessagePair(String userId, String sessionId, String userPrompt, String assistantReply) {
        ChatMessageEntity userMsg = new ChatMessageEntity();
        userMsg.setMessageId("msg_" + UUID.randomUUID().toString().replace("-", ""));
        userMsg.setUserId(userId);
        userMsg.setSessionId(sessionId);
        userMsg.setRole("user");
        userMsg.setContent(userPrompt);
        chatMessageMapper.insert(userMsg);

        if (StringUtils.hasText(assistantReply)) {
            ChatMessageEntity assistantMsg = new ChatMessageEntity();
            assistantMsg.setMessageId("msg_" + UUID.randomUUID().toString().replace("-", ""));
            assistantMsg.setUserId(userId);
            assistantMsg.setSessionId(sessionId);
            assistantMsg.setRole("assistant");
            assistantMsg.setContent(assistantReply);
            chatMessageMapper.insert(assistantMsg);
        }

        CompletableFuture.runAsync(() -> {
            try {
                episodes.record(userMsg);
            } catch (Exception ex) {
                log.warn("Failed to index event for source message {}", userMsg.getMessageId(), ex);
            }
        }, CHAT_EXECUTOR);
    }

    private void sendEvent(SseEmitter emitter, String eventName, Object data) throws IOException {
        emitter.send(SseEmitter.event()
                .name(eventName)
                .data(objectMapper.writeValueAsString(data)));
    }

    private static final class IngredientCheckOutcome {
        private final IngredientCheckResponse response;
        private final boolean unavailable;

        private IngredientCheckOutcome(IngredientCheckResponse response, boolean unavailable) {
            this.response = response;
            this.unavailable = unavailable;
        }

        private static IngredientCheckOutcome available(IngredientCheckResponse response) {
            return new IngredientCheckOutcome(response, false);
        }

        private static IngredientCheckOutcome unavailable() {
            return new IngredientCheckOutcome(null, true);
        }

        private IngredientCheckResponse getResponse() {
            return response;
        }

        private boolean isUnavailable() {
            return unavailable;
        }
    }
}
