package com.finguard.coreapi.domain.notification.entity;

import com.finguard.coreapi.domain.alert.entity.Alert;
import com.finguard.coreapi.global.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 비동기 알림 발송 재시도 관리 엔티티 ({@code notification_retries}).
 * Kafka/RabbitMQ 없이 {@code @Async} + DB 재시도 스케줄러로 신뢰성 있는 알림 발송을 보장한다.
 */
@Getter
@Entity
@Table(
        name = "notification_retries",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_notification_retries_alert_channel",
                        columnNames = {"alert_id", "channel"}
                )
        },
        indexes = {
                @Index(
                        name = "idx_notification_retries_status_next_retry",
                        columnList = "status, next_retry_at"
                ),
                @Index(
                        name = "idx_notification_retries_status_lease",
                        columnList = "status, processing_expires_at"
                )
        }
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class NotificationRetry extends BaseTimeEntity {

    private static final int DEFAULT_MAX_RETRIES = 3;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "alert_id", nullable = false)
    private Alert alert;

    @Enumerated(EnumType.STRING)
    @Column(name = "channel", nullable = false, length = 20)
    private NotificationChannel channel;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private NotificationStatus status;

    @Column(name = "retry_count", nullable = false)
    private int retryCount;

    @Column(name = "max_retries", nullable = false)
    private int maxRetries;

    @Column(name = "next_retry_at", nullable = false)
    private Instant nextRetryAt;

    @Column(name = "processing_expires_at")
    private Instant processingExpiresAt;

    @Column(name = "last_error_message", length = 500)
    private String lastErrorMessage;

    @Column(name = "sent_at")
    private Instant sentAt;

    private NotificationRetry(
            Alert alert,
            NotificationChannel channel,
            int maxRetries,
            Instant nextRetryAt
    ) {
        if (maxRetries < 0) {
            throw new IllegalArgumentException("최대 재시도 횟수는 0 이상이어야 합니다.");
        }
        this.alert = alert;
        this.channel = channel;
        this.status = NotificationStatus.PENDING;
        this.retryCount = 0;
        this.maxRetries = maxRetries;
        this.nextRetryAt = nextRetryAt;
    }

    public static NotificationRetry create(Alert alert, NotificationChannel channel, Instant nextRetryAt) {
        return new NotificationRetry(alert, channel, DEFAULT_MAX_RETRIES, nextRetryAt);
    }

    public void markProcessing(Instant leaseExpiresAt) {
        this.status = NotificationStatus.PROCESSING;
        this.processingExpiresAt = leaseExpiresAt;
    }

    public void markSent(Instant sentAt) {
        this.status = NotificationStatus.SENT;
        this.sentAt = sentAt;
        this.processingExpiresAt = null;
        this.lastErrorMessage = null;
    }

    /**
     * 발송 실패를 기록하고 최대 재시도 횟수 도달 여부에 따라 PENDING(재시도 예약) 또는 DEAD_LETTER로 전이한다.
     */
    public void recordFailure(String errorMessage, Instant nextRetryAt) {
        this.retryCount++;
        this.processingExpiresAt = null;
        this.lastErrorMessage = truncateError(errorMessage);
        if (this.retryCount >= this.maxRetries) {
            this.status = NotificationStatus.DEAD_LETTER;
        } else {
            this.status = NotificationStatus.PENDING;
            this.nextRetryAt = nextRetryAt;
        }
    }

    /**
     * 비활성화되었거나 탈퇴한 계정의 대기 알림을 발송하지 않고 즉시 종결(DEAD_LETTER)한다.
     */
    public void cancelForInactiveUser(String reason) {
        this.status = NotificationStatus.DEAD_LETTER;
        this.processingExpiresAt = null;
        this.lastErrorMessage = truncateError(reason);
    }

    private static String truncateError(String errorMessage) {
        if (errorMessage == null || errorMessage.length() <= 500) {
            return errorMessage;
        }
        return errorMessage.substring(0, 500);
    }
}
