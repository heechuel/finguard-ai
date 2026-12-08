package com.finguard.coreapi.domain.transaction.dto;

import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;

/**
 * 카테고리별 승인 지출 집계 항목 DTO.
 */
public record CategorySpendingResponse(
        TransactionCategory category,
        long totalAmount,
        long transactionCount,
        double ratioPercent
) {
}
