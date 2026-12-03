package com.finguard.mockcard.domain;

import java.time.Instant;

/**
 * 인메모리 Mock 거래내역 표준 레코드.
 * 카드사 A/B 컨트롤러 응답 시 각 카드사 고유 스펙 DTO로 변환된다.
 */
public record MockTransactionRecord(
        String externalTxId,
        String merchantName,
        String category,
        long amount,
        String currency,
        String status,
        Instant transactedAt
) {
}
