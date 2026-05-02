package com.nuonuo.common.alert;

import java.time.Instant;

/**
 * 告警事件模型，用于描述系统核心链路异常或降级事件。
 *
 * @param alertKey   用于防抖去重的告警键（如 http_5xx:/api/v1/chat）
 * @param level      告警级别（WARN / ERROR / CRITICAL）
 * @param title      告警标题
 * @param message    告警详情
 * @param occurredAt 发生时间
 */
public record AlertEvent(
        String alertKey,
        String level,
        String title,
        String message,
        Instant occurredAt
) {
    public static AlertEvent error(String alertKey, String title, String message) {
        return new AlertEvent(alertKey, "ERROR", title, message, Instant.now());
    }
}
