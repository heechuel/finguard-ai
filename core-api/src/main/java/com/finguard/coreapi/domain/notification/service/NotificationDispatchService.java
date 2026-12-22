package com.finguard.coreapi.domain.notification.service;

import com.finguard.coreapi.domain.notification.service.NotificationRetryPersistenceService.DispatchTarget;
import com.finguard.coreapi.global.config.AsyncConfig;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * {@code @Async} 비동기 알림 발송 및 실패 시 지수 백오프 재시도 예약 오케스트레이터.
 *
 * <p>{@code AFTER_COMMIT} 이벤트 리스너로 DB 커밋 완료 후에만 비동기 스레드를 실행해
 * 커밋 전 조회 레이스 컨디션을 차단하고, 외부 발송 구간은 트랜잭션 밖에서 실행해 DB 커넥션을 점유하지 않는다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationDispatchService {

    private final NotificationRetryPersistenceService persistenceService;
    private final NotificationSender notificationSender;

    @Async(AsyncConfig.NOTIFICATION_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onNotificationCreated(NotificationCreatedEvent event) {
        dispatch(event.notificationRetryId());
    }

    public void dispatch(Long retryId) {
        Optional<DispatchTarget> claimed = persistenceService.claimAndLoad(retryId);
        if (claimed.isEmpty()) {
            return;
        }

        DispatchTarget target = claimed.get();
        try {
            notificationSender.send(target.channel(), target.payload());
        } catch (RuntimeException ex) {
            String message = (ex.getMessage() != null && !ex.getMessage().isBlank())
                    ? ex.getMessage()
                    : ex.getClass().getSimpleName();
            try {
                persistenceService.recordFailure(retryId, message, Instant.now());
            } catch (RuntimeException persistEx) {
                log.error("알림 실패 상태 기록 중 DB 오류(리스 만료 시 자동 회수 예정): retryId={}", retryId, persistEx);
            }
            log.warn("알림 발송 실패로 재시도/DLQ 처리: retryId={}, channel={}, reason={}",
                    retryId, target.channel(), message);
            return;
        }

        try {
            persistenceService.markSent(retryId, Instant.now());
        } catch (RuntimeException persistEx) {
            log.error("알림 발송 성공 상태 기록 중 DB 오류(리스 만료 시 재점검 예정): retryId={}", retryId, persistEx);
        }
    }
}
