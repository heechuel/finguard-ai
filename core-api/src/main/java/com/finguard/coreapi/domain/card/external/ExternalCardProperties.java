package com.finguard.coreapi.domain.card.external;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 외부 카드사(mock-card-server) 연동 설정 프로퍼티.
 */
@ConfigurationProperties(prefix = "finguard.external")
public record ExternalCardProperties(
        String mockCardBaseUrl,
        int syncPageSize,
        int syncOverlapSeconds,
        int connectTimeoutMs,
        int readTimeoutMs,
        int maxSyncPages,
        int maxSyncPageItems,
        int maxSyncTotalTransactions,
        long syncDeadlineMs,
        int perUserMaxConcurrentCalls
) {
    public ExternalCardProperties {
        if (syncPageSize <= 0) {
            syncPageSize = 100;
        }
        if (syncOverlapSeconds < 0) {
            syncOverlapSeconds = 300;
        }
        if (connectTimeoutMs <= 0) {
            connectTimeoutMs = 1_000;
        }
        if (readTimeoutMs <= 0) {
            readTimeoutMs = 2_000;
        }
        if (maxSyncPages <= 0) {
            maxSyncPages = 100;
        }
        if (maxSyncPageItems <= 0) {
            maxSyncPageItems = 500;
        }
        if (maxSyncTotalTransactions <= 0) {
            maxSyncTotalTransactions = 5_000;
        }
        if (syncDeadlineMs <= 0) {
            syncDeadlineMs = 15_000L;
        }
        if (perUserMaxConcurrentCalls <= 0) {
            perUserMaxConcurrentCalls = 2;
        }
    }
}
