package com.finguard.coreapi.domain.notification.repository;

import com.finguard.coreapi.domain.notification.entity.NotificationChannel;
import com.finguard.coreapi.domain.notification.entity.NotificationRetry;
import com.finguard.coreapi.domain.notification.entity.NotificationStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 비동기 알림 발송 재시도 큐 JPA 리포지토리.
 * {@code idx_notification_retries_status_next_retry (status, next_retry_at)} 인덱스를 활용해 재시도 대상을 조회한다.
 */
public interface NotificationRetryRepository extends JpaRepository<NotificationRetry, Long> {

    Optional<NotificationRetry> findByAlertIdAndChannel(Long alertId, NotificationChannel channel);

    List<NotificationRetry> findAllByAlertId(Long alertId);

    /**
     * 동일 알림에 대한 중복 동시 발송을 방지하기 위해 PENDING → PROCESSING 상태를 원자적으로 선점하고 리스 만료 시각을 기록한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE NotificationRetry nr
               SET nr.status = com.finguard.coreapi.domain.notification.entity.NotificationStatus.PROCESSING,
                   nr.processingExpiresAt = :leaseExpiresAt
             WHERE nr.id = :id
               AND nr.status = com.finguard.coreapi.domain.notification.entity.NotificationStatus.PENDING
            """)
    int claimForProcessing(@Param("id") Long id, @Param("leaseExpiresAt") Instant leaseExpiresAt);

    /**
     * 리스가 만료된 PROCESSING 항목 중 이번 회수로 최대 재시도 횟수에 도달한 행을 DEAD_LETTER로 종결한다.
     * (무한 크래시 루프를 유발하는 독성 알림 격리)
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE NotificationRetry nr
               SET nr.status = com.finguard.coreapi.domain.notification.entity.NotificationStatus.DEAD_LETTER,
                   nr.retryCount = nr.retryCount + 1,
                   nr.processingExpiresAt = NULL,
                   nr.lastErrorMessage = :reason
             WHERE nr.status = com.finguard.coreapi.domain.notification.entity.NotificationStatus.PROCESSING
               AND (nr.processingExpiresAt IS NULL OR nr.processingExpiresAt <= :now)
               AND (nr.retryCount + 1) >= nr.maxRetries
            """)
    int deadLetterExpiredProcessing(@Param("now") Instant now, @Param("reason") String reason);

    /**
     * 리스가 만료된 PROCESSING 항목 중 재시도 여유가 남은 행을 PENDING으로 되돌려 스케줄러가 재처리하도록 복구한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE NotificationRetry nr
               SET nr.status = com.finguard.coreapi.domain.notification.entity.NotificationStatus.PENDING,
                   nr.retryCount = nr.retryCount + 1,
                   nr.nextRetryAt = :now,
                   nr.processingExpiresAt = NULL,
                   nr.lastErrorMessage = :reason
             WHERE nr.status = com.finguard.coreapi.domain.notification.entity.NotificationStatus.PROCESSING
               AND (nr.processingExpiresAt IS NULL OR nr.processingExpiresAt <= :now)
               AND (nr.retryCount + 1) < nr.maxRetries
            """)
    int requeueExpiredProcessing(@Param("now") Instant now, @Param("reason") String reason);

    @Query("""
            SELECT nr
              FROM NotificationRetry nr
              JOIN FETCH nr.alert a
              JOIN FETCH a.user u
             WHERE nr.id = :id
            """)
    Optional<NotificationRetry> findWithAlertAndUserById(@Param("id") Long id);

    @Query("""
            SELECT nr.id
              FROM NotificationRetry nr
             WHERE nr.status = :status
               AND nr.nextRetryAt <= :now
             ORDER BY nr.nextRetryAt ASC
            """)
    List<Long> findDueRetryIds(
            @Param("status") NotificationStatus status,
            @Param("now") Instant now,
            Pageable pageable
    );
}
