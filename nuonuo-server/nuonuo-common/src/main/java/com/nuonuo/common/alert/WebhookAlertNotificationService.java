package com.nuonuo.common.alert;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 基于 Webhook 的轻量级告警通知实现，内置冷却窗口防抖。
 * 未配置 webhookUrl 时自动降级为结构化 ERROR 日志，保证本地与测试环境零外部依赖。
 */
@Service
public class WebhookAlertNotificationService implements AlertNotificationService {

    private static final Logger log = LoggerFactory.getLogger(WebhookAlertNotificationService.class);
    private static final Duration DEFAULT_COOLDOWN = Duration.ofMinutes(5);
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    private final String webhookUrl;
    private final Duration cooldown;
    private final Map<String, Instant> lastSentMap = new ConcurrentHashMap<>();
    private final Consumer<AlertEvent> sender;

    @org.springframework.beans.factory.annotation.Autowired
    public WebhookAlertNotificationService(
            @Value("${nuonuo.alert.webhook-url:}") String webhookUrl) {
        this(webhookUrl, DEFAULT_COOLDOWN, null);
    }

    WebhookAlertNotificationService(String webhookUrl, Duration cooldown, Consumer<AlertEvent> customSender) {
        this.webhookUrl = webhookUrl == null ? "" : webhookUrl.trim();
        this.cooldown = cooldown == null ? DEFAULT_COOLDOWN : cooldown;
        this.sender = customSender != null ? customSender : this::sendWebhook;
    }

    @Override
    public void notify(AlertEvent event) {
        if (event == null || event.alertKey() == null || event.alertKey().isBlank()) {
            return;
        }
        Instant now = Instant.now();
        Instant lastSent = lastSentMap.get(event.alertKey());
        if (lastSent != null && Duration.between(lastSent, now).compareTo(cooldown) < 0) {
            return;
        }
        log.error("[ALERT][{}] {} - {}", event.level(), event.title(), event.message());
        if (webhookUrl.isEmpty()) {
            lastSentMap.put(event.alertKey(), now);
            return;
        }
        try {
            sender.accept(event);
            lastSentMap.put(event.alertKey(), now);
        } catch (Exception ex) {
            log.warn("Failed to dispatch alert webhook for key={}: {}", event.alertKey(), ex.getMessage());
        }
    }

    private void sendWebhook(AlertEvent event) {
        String payload = String.format(
                "{\"msgtype\":\"text\",\"text\":{\"content\":\"[%s] %s\\n%s\"}}",
                event.level(),
                escapeJson(event.title()),
                escapeJson(event.message())
        );
        HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(webhookUrl))
                .timeout(Duration.ofSeconds(3))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
    }

    private static String escapeJson(String input) {
        if (input == null) {
            return "";
        }
        return input.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }
}
