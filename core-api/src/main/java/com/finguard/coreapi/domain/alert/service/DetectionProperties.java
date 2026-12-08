package com.finguard.coreapi.domain.alert.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 규칙 기반 이상거래 탐지 임계치 설정 프로퍼티.
 */
@ConfigurationProperties(prefix = "finguard.detection")
public record DetectionProperties(
        long highAmountThreshold,
        int rapidRepeatWindowMinutes,
        int rapidRepeatMinCount,
        int nightStartHourKst,
        int nightEndHourKst,
        long nightMinAmount
) {
    public DetectionProperties {
        if (highAmountThreshold <= 0) {
            highAmountThreshold = 1_000_000L;
        }
        if (rapidRepeatWindowMinutes <= 0) {
            rapidRepeatWindowMinutes = 5;
        }
        if (rapidRepeatMinCount < 2) {
            rapidRepeatMinCount = 3;
        }
        if (nightStartHourKst < 0 || nightStartHourKst > 23) {
            nightStartHourKst = 0;
        }
        if (nightEndHourKst < 1 || nightEndHourKst > 24) {
            nightEndHourKst = 5;
        }
        if (nightMinAmount < 0) {
            nightMinAmount = 50_000L;
        }
    }
}
