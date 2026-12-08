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
     * 동일 알림에 대한 중복 동시 발송을 방지하기 위해 PENDING → PROCESSING 상태를 원자적으로 선점한다.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE NotificationRetry nr
               SET nr.status = com.finguard.coreapi.domain.notification.entity.NotificationStatus.PROCESSING
             WHERE nr.id = :id
               AND nr.status = com.finguard.coreapi.domain.notification.entity.NotificationStatus.PENDING
            """)
    int claimForProcessing(@Param("id") Long id);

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
