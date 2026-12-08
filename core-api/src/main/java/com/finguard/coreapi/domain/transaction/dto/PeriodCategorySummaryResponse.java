package com.finguard.coreapi.domain.transaction.dto;

import java.time.Instant;
import java.util.List;

/**
 * 임의 기간(UTC) 카테고리별 승인 지출 집계 응답 DTO.
 */
public record PeriodCategorySummaryResponse(
        Instant periodFrom,
        Instant periodToExclusive,
        long totalApprovedAmount,
        long totalApprovedCount,
        List<CategorySpendingResponse> categories
) {
}
