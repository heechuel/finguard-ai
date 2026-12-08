package com.finguard.coreapi.domain.alert.dto;

import com.finguard.coreapi.domain.alert.entity.Alert;
import com.finguard.coreapi.domain.alert.entity.AlertSeverity;
import com.finguard.coreapi.domain.alert.entity.AlertStatus;
import com.finguard.coreapi.domain.alert.entity.AlertType;
import java.time.Instant;

/**
 * 알림 단건 응답 DTO.
 */
public record AlertResponse(
        Long alertId,
        Long transactionId,
        AlertType alertType,
        AlertSeverity severity,
        String title,
        String message,
        AlertStatus status,
        Instant readAt,
        Instant createdAt
) {
    public static AlertResponse from(Alert alert) {
        return new AlertResponse(
                alert.getId(),
                alert.getTransaction() != null ? alert.getTransaction().getId() : null,
                alert.getAlertType(),
                alert.getSeverity(),
                alert.getTitle(),
                alert.getMessage(),
                alert.getStatus(),
                alert.getReadAt(),
                alert.getCreatedAt()
        );
    }
}
