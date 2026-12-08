package com.finguard.coreapi.domain.transaction.dto;

import java.time.Instant;
import java.util.List;

/**
 * Keyset(No-Offset) 커서 기반 거래내역 페이징 응답 DTO.
 * 딥 페이지 조회 시 OFFSET 스킵 병목 없이 복합 커서 {@code (transactedAt, id)}로 O(log N) 조회를 보장한다.
 */
public record TransactionCursorPageResponse(
        List<TransactionSummaryResponse> items,
        int size,
        boolean hasNext,
        Instant nextCursorTransactedAt,
        Long nextCursorId
) {
    public static TransactionCursorPageResponse of(List<TransactionSummaryResponse> fetchedPlusOne, int size) {
        boolean hasNext = fetchedPlusOne.size() > size;
        List<TransactionSummaryResponse> pageItems = hasNext
                ? fetchedPlusOne.subList(0, size)
                : fetchedPlusOne;

        Instant nextTs = null;
        Long nextId = null;
        if (hasNext && !pageItems.isEmpty()) {
            TransactionSummaryResponse last = pageItems.get(pageItems.size() - 1);
            nextTs = last.transactedAt();
            nextId = last.transactionId();
        }
        return new TransactionCursorPageResponse(pageItems, size, hasNext, nextTs, nextId);
    }
}
