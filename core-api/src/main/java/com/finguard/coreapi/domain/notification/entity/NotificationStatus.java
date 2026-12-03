package com.finguard.coreapi.domain.notification.entity;

/**
 * 비동기 알림 발송 및 재시도 처리 상태.
 */
public enum NotificationStatus {
    PENDING,
    PROCESSING,
    SENT,
    FAILED,
    DEAD_LETTER
}
