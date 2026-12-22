package com.finguard.coreapi.domain.transaction.dto;

import java.util.List;

/**
 * 거래내역 페이징 조회 표준 응답 DTO.
 */
public record TransactionPageResponse(
        List<TransactionSummaryResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext
) {
    public static TransactionPageResponse of(
            List<TransactionSummaryResponse> items,
            int page,
            int size,
            long totalElements
    ) {
        long rawTotalPages = totalElements == 0 ? 0L : (totalElements + size - 1L) / size;
        int totalPages = rawTotalPages > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) rawTotalPages;
        boolean hasNext = ((long) page + 1L) * size < totalElements;
        return new TransactionPageResponse(items, page, size, totalElements, totalPages, hasNext);
    }
}
