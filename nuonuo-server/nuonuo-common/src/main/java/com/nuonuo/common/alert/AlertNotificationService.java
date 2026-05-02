package com.nuonuo.common.alert;

/**
 * 核心链路告警通知服务。
 */
public interface AlertNotificationService {

    /**
     * 发送告警事件；实现类应具备防抖与失败降级能力，不得向调用方抛出异常。
     *
     * @param event 告警事件
     */
    void notify(AlertEvent event);
}
