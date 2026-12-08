package com.finguard.coreapi.domain.notification.service;

/**
 * 알림 재시도 엔티티 저장 후 트랜잭션 커밋 시점에 비동기 발송을 트리거하는 내부 도메인 이벤트.
 */
public record NotificationCreatedEvent(Long notificationRetryId) {
}
