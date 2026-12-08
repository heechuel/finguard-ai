package com.finguard.coreapi.domain.notification.service;

import com.finguard.coreapi.domain.alert.entity.AlertSeverity;
import com.finguard.coreapi.domain.alert.entity.AlertType;
import com.finguard.coreapi.domain.notification.entity.NotificationChannel;

/**
 * 외부 알림 채널(PUSH, EMAIL, WEBHOOK) 발송 추상화 인터페이스.
 */
public interface NotificationSender {

    void send(NotificationChannel channel, NotificationPayload payload);

    record NotificationPayload(
            Long alertId,
            Long userId,
            String recipientEmail,
            AlertType alertType,
            AlertSeverity severity,
            String title,
            String message
    ) {
    }
}
