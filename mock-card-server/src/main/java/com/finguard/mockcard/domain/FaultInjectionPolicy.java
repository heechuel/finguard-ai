package com.finguard.mockcard.domain;

/**
 * 카드사별 장애·지연 주입 정책 (3주차 Resilience4j Before/After 실험 대응).
 */
public record FaultInjectionPolicy(
        long delayMs,
        double failureRate,
        Integer forceStatusCode
) {
    public static FaultInjectionPolicy normal() {
        return new FaultInjectionPolicy(0L, 0.0, null);
    }
}
