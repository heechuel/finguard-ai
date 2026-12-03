package com.finguard.coreapi.domain.alert.entity;

/**
 * 이상거래 탐지 및 예산 경고 알림 유형.
 */
public enum AlertType {
    ANOMALY_HIGH_AMOUNT,
    ANOMALY_RAPID_REPEAT,
    ANOMALY_NIGHT_SPEND,
    BUDGET_WARNING,
    BUDGET_EXCEEDED
}
