package com.finguard.coreapi.domain.notification.service;

import com.finguard.coreapi.domain.notification.entity.NotificationChannel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 로컬/개발 환경용 기본 알림 발송 구현체 (구조화 로그 출력).
 */
@Slf4j
@Component
public class LoggingNotificationSender implements NotificationSender {

    @Override
    public void send(NotificationChannel channel, NotificationPayload payload) {
        log.info("알림 발송 완료: channel={}, alertId={}, userId={}, type={}, severity={}, title={}",
                channel, payload.alertId(), payload.userId(), payload.alertType(), payload.severity(), payload.title());
    }
}
