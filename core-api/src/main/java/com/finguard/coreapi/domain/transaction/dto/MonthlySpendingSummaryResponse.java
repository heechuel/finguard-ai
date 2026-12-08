package com.finguard.coreapi.domain.transaction.dto;

import java.time.Instant;
import java.util.List;

/**
 * 월별(UTC 기준) 지출 요약 및 카테고리별 집계 응답 DTO.
 */
public record MonthlySpendingSummaryResponse(
        String month,
        Instant periodFrom,
        Instant periodToExclusive,
        long totalApprovedAmount,
        long totalApprovedCount,
        long totalCanceledAmount,
        long totalCanceledCount,
        List<CategorySpendingResponse> categories
) {
}
