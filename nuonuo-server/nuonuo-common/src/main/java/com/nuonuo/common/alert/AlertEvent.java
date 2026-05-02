package com.nuonuo.common.alert;

import java.time.Instant;
import java.util.Objects;

/**
 * 告警事件模型，用于描述系统核心链路异常或降级事件。
 */
public class AlertEvent {

    private String alertKey;
    private String level;
    private String title;
    private String message;
    private Instant occurredAt;

    public AlertEvent() {
    }

    public AlertEvent(String alertKey, String level, String title, String message, Instant occurredAt) {
        this.alertKey = alertKey;
        this.level = level;
        this.title = title;
        this.message = message;
        this.occurredAt = occurredAt;
    }

    public static AlertEvent error(String alertKey, String title, String message) {
        return new AlertEvent(alertKey, "ERROR", title, message, Instant.now());
    }

    public String getAlertKey() {
        return alertKey;
    }

    public void setAlertKey(String alertKey) {
        this.alertKey = alertKey;
    }

    public String getLevel() {
        return level;
    }

    public void setLevel(String level) {
        this.level = level;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public void setOccurredAt(Instant occurredAt) {
        this.occurredAt = occurredAt;
    }

    public String alertKey() {
        return alertKey;
    }

    public String level() {
        return level;
    }

    public String title() {
        return title;
    }

    public String message() {
        return message;
    }

    public Instant occurredAt() {
        return occurredAt;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof AlertEvent that)) {
            return false;
        }
        return Objects.equals(alertKey, that.alertKey)
                && Objects.equals(level, that.level)
                && Objects.equals(title, that.title)
                && Objects.equals(message, that.message)
                && Objects.equals(occurredAt, that.occurredAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(alertKey, level, title, message, occurredAt);
    }

    @Override
    public String toString() {
        return "AlertEvent{" +
                "alertKey='" + alertKey + '\'' +
                ", level='" + level + '\'' +
                ", title='" + title + '\'' +
                ", message='" + message + '\'' +
                ", occurredAt=" + occurredAt +
                '}';
    }
}
