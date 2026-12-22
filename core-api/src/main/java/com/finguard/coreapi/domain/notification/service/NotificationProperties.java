package com.finguard.coreapi.domain.notification.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 비동기 알림 발송 및 DB 기반 지수 백오프 재시도 설정 프로퍼티.
 */
@ConfigurationProperties(prefix = "finguard.notification")
public record NotificationProperties(
        long retryBaseDelaySeconds,
        long retryPollIntervalMs,
        int retryBatchSize,
        boolean schedulerEnabled,
        long processingLeaseSeconds
) {
    public NotificationProperties {
        if (retryBaseDelaySeconds <= 0) {
            retryBaseDelaySeconds = 30L;
        }
        if (retryPollIntervalMs <= 0) {
            retryPollIntervalMs = 30_000L;
        }
        if (retryBatchSize <= 0) {
            retryBatchSize = 50;
        }
        if (processingLeaseSeconds <= 0) {
            processingLeaseSeconds = 60L;
        }
    }
}
