package com.finguard.coreapi.domain.notification.service;

import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * {@code notification_retries} 테이블의 만기 {@code PENDING} 알림을 주기적으로 재발송하는 DB 기반 재시도 스케줄러.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NotificationRetryScheduler {

    private final NotificationRetryPersistenceService persistenceService;
    private final NotificationDispatchService dispatchService;
    private final NotificationProperties properties;

    @Scheduled(fixedDelayString = "${finguard.notification.retry-poll-interval-ms:30000}")
    public void pollAndRetry() {
        if (!properties.schedulerEnabled()) {
            return;
        }
        int processed = processDueRetries(Instant.now());
        if (processed > 0) {
            log.info("DB 알림 재시도 스케줄러 처리 완료: processedCount={}", processed);
        }
    }

    public int processDueRetries(Instant referenceTime) {
        List<Long> dueIds = persistenceService.findDueRetryIds(referenceTime, properties.retryBatchSize());
        for (Long retryId : dueIds) {
            dispatchService.dispatch(retryId);
        }
        return dueIds.size();
    }
}
