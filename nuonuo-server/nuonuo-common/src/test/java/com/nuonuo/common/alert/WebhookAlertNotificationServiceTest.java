package com.nuonuo.common.alert;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

class WebhookAlertNotificationServiceTest {

    @Test
    void shouldDeduplicateAlertsWithinCooldownWindow() {
        AtomicInteger sentCount = new AtomicInteger(0);
        WebhookAlertNotificationService service = new WebhookAlertNotificationService(
                "https://example.com/webhook",
                Duration.ofMinutes(5),
                event -> sentCount.incrementAndGet()
        );

        AlertEvent event = AlertEvent.error("http_5xx:/api/v1/chat", "5xx Error", "NPE");
        service.notify(event);
        service.notify(event);
        service.notify(event);

        assertEquals(1, sentCount.get());
    }

    @Test
    void shouldDegradeGracefullyWhenWebhookUrlIsBlank() {
        WebhookAlertNotificationService service = new WebhookAlertNotificationService("");
        assertDoesNotThrow(() -> service.notify(AlertEvent.error("test_key", "Title", "Body")));
    }
}
