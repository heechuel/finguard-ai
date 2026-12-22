package com.finguard.coreapi.domain.notification.service;

import com.finguard.coreapi.domain.alert.entity.Alert;
import com.finguard.coreapi.domain.notification.entity.NotificationChannel;
import com.finguard.coreapi.domain.notification.entity.NotificationRetry;
import com.finguard.coreapi.domain.notification.entity.NotificationStatus;
import com.finguard.coreapi.domain.notification.repository.NotificationRetryRepository;
import com.finguard.coreapi.domain.notification.service.NotificationSender.NotificationPayload;
import com.finguard.coreapi.domain.user.entity.UserStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 비동기 알림 발송 상태 전이를 짧은 DB 트랜잭션 경계로만 수행하는 영속화 전용 서비스.
 * 외부 알림 채널 호출은 {@link NotificationDispatchService}에서 트랜잭션 밖으로 분리한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@EnableConfigurationProperties(NotificationProperties.class)
public class NotificationRetryPersistenceService {

    private final NotificationRetryRepository retryRepository;
    private final NotificationProperties properties;

    /**
     * PENDING 상태의 재시도 행을 PROCESSING으로 원자적 선점하고 발송에 필요한 페이로드를 로드한다.
     * 계정이 이미 비활성화·탈퇴 상태라면 발송을 취소(DEAD_LETTER)하고 빈 결과를 반환한다.
     */
    @Transactional
    public Optional<DispatchTarget> claimAndLoad(Long retryId) {
        Instant leaseExpiresAt = Instant.now().plusSeconds(properties.processingLeaseSeconds());
        int updated = retryRepository.claimForProcessing(retryId, leaseExpiresAt);
        if (updated == 0) {
            return Optional.empty();
        }
        Optional<NotificationRetry> loaded = retryRepository.findWithAlertAndUserById(retryId);
        if (loaded.isEmpty()) {
            return Optional.empty();
        }
        NotificationRetry retry = loaded.get();
        Alert alert = retry.getAlert();
        if (alert.getUser().getStatus() != UserStatus.ACTIVE) {
            retry.cancelForInactiveUser("비활성화되었거나 탈퇴한 계정의 알림 발송이 취소되었습니다.");
            log.info("비활성/탈퇴 계정 알림 발송 취소: retryId={}, userId={}, status={}",
                    retry.getId(), alert.getUser().getId(), alert.getUser().getStatus());
            return Optional.empty();
        }
        NotificationPayload payload = new NotificationPayload(
                alert.getId(),
                alert.getUser().getId(),
                alert.getUser().getEmail(),
                alert.getAlertType(),
                alert.getSeverity(),
                alert.getTitle(),
                alert.getMessage()
        );
        return Optional.of(new DispatchTarget(retry.getId(), retry.getChannel(), payload));
    }

    /**
     * 워커 크래시·DB 커넥션 고갈 등으로 리스가 만료된 PROCESSING 행을 PENDING 또는 DEAD_LETTER로 회수한다.
     */
    @Transactional
    public int recoverExpiredLeases(Instant now) {
        int deadLettered = retryRepository.deadLetterExpiredProcessing(
                now,
                "처리 리스 만료로 최대 재시도 횟수를 초과해 종결되었습니다."
        );
        int requeued = retryRepository.requeueExpiredProcessing(
                now,
                "이전 워커 처리 리스 만료로 재시도 큐로 복구되었습니다."
        );
        return deadLettered + requeued;
    }

    @Transactional
    public void markSent(Long retryId, Instant sentAt) {
        retryRepository.findById(retryId).ifPresent(retry -> retry.markSent(sentAt));
    }

    @Transactional
    public void recordFailure(Long retryId, String errorMessage, Instant now) {
        retryRepository.findById(retryId).ifPresent(retry -> {
            long backoffSeconds = calculateExponentialBackoffSeconds(retry.getRetryCount());
            Instant nextRetryAt = now.plusSeconds(backoffSeconds);
            retry.recordFailure(errorMessage, nextRetryAt);
        });
    }

    @Transactional(readOnly = true)
    public List<Long> findDueRetryIds(Instant now, int batchSize) {
        return retryRepository.findDueRetryIds(
                NotificationStatus.PENDING,
                now,
                PageRequest.of(0, batchSize)
        );
    }

    private long calculateExponentialBackoffSeconds(int currentRetryCount) {
        int exponent = Math.min(currentRetryCount, 10);
        return properties.retryBaseDelaySeconds() * (1L << exponent);
    }

    public record DispatchTarget(
            Long retryId,
            NotificationChannel channel,
            NotificationPayload payload
    ) {
    }
}
