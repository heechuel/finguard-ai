package com.finguard.coreapi.domain.transaction.dto;

import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import java.time.Instant;

/**
 * 거래내역 동적 필터 조회 조건 레코드.
 */
public record TransactionSearchCondition(
        Instant from,
        Instant to,
        TransactionCategory category,
        Long cardConnectionId,
        TransactionStatus status,
        String merchantKeyword,
        Long minAmount,
        Long maxAmount
) {
}
