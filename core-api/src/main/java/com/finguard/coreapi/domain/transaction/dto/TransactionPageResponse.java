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
        int totalPages = totalElements == 0 ? 0 : (int) ((totalElements + size - 1) / size);
        boolean hasNext = (long) (page + 1) * size < totalElements;
        return new TransactionPageResponse(items, page, size, totalElements, totalPages, hasNext);
    }
}
