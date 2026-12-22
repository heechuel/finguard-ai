package com.finguard.coreapi.domain.alert.entity;

import com.finguard.coreapi.domain.transaction.entity.Transaction;
import com.finguard.coreapi.domain.user.entity.User;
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
 * 이상거래 탐지 및 예산 초과 알림 이력 엔티티 ({@code alerts}).
 */
@Getter
@Entity
@Table(
        name = "alerts",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_alerts_transaction_type",
                        columnNames = {"transaction_id", "alert_type"}
                )
        },
        indexes = {
                @Index(
                        name = "idx_alerts_user_status_created",
                        columnList = "user_id, status, created_at"
                )
        }
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Alert extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "transaction_id")
    private Transaction transaction;

    @Enumerated(EnumType.STRING)
    @Column(name = "alert_type", nullable = false, length = 30)
    private AlertType alertType;

    @Enumerated(EnumType.STRING)
    @Column(name = "severity", nullable = false, length = 20)
    private AlertSeverity severity;

    @Column(name = "title", nullable = false, length = 150)
    private String title;

    @Column(name = "message", nullable = false, length = 500)
    private String message;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private AlertStatus status;

    @Column(name = "read_at")
    private Instant readAt;

    private Alert(
            User user,
            Transaction transaction,
            AlertType alertType,
            AlertSeverity severity,
            String title,
            String message
    ) {
        this.user = user;
        this.transaction = transaction;
        this.alertType = alertType;
        this.severity = severity;
        this.title = title;
        this.message = message;
        this.status = AlertStatus.UNREAD;
    }

    public static Alert create(
            User user,
            Transaction transaction,
            AlertType alertType,
            AlertSeverity severity,
            String title,
            String message
    ) {
        return new Alert(user, transaction, alertType, severity, title, message);
    }

    public void markAsRead(Instant readAt) {
        this.status = AlertStatus.READ;
        this.readAt = readAt;
    }

    public void dismiss() {
        this.status = AlertStatus.DISMISSED;
    }
}
