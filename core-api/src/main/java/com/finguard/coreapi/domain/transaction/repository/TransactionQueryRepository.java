package com.finguard.coreapi.domain.transaction.repository;

import com.finguard.coreapi.domain.transaction.dto.TransactionCursorPageResponse;
import com.finguard.coreapi.domain.transaction.dto.TransactionPageResponse;
import com.finguard.coreapi.domain.transaction.dto.TransactionSearchCondition;
import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import java.time.Instant;
import java.util.List;

/**
 * QueryDSL 기반 거래내역 동적 필터 조회 및 기간별·카테고리별 지출 집계 커스텀 리포지토리.
 */
public interface TransactionQueryRepository {

    TransactionPageResponse searchTransactions(
            Long userId,
            TransactionSearchCondition condition,
            int page,
            int size
    );

    TransactionCursorPageResponse searchTransactionsByCursor(
            Long userId,
            TransactionSearchCondition condition,
            Instant cursorTransactedAt,
            Long cursorId,
            int size
    );

    List<CategoryAggregation> aggregateApprovedByCategory(
            Long userId,
            Instant periodFrom,
            Instant periodToExclusive
    );

    List<StatusAggregation> aggregateByStatus(
            Long userId,
            Instant periodFrom,
            Instant periodToExclusive
    );

    long sumApprovedAmount(
            Long userId,
            TransactionCategory category,
            Instant periodFrom,
            Instant periodToExclusive
    );

    record CategoryAggregation(
            TransactionCategory category,
            Long totalAmount,
            Long transactionCount
    ) {
        public long safeAmount() {
            return totalAmount == null ? 0L : totalAmount;
        }

        public long safeCount() {
            return transactionCount == null ? 0L : transactionCount;
        }
    }

    record StatusAggregation(
            TransactionStatus status,
            Long totalAmount,
            Long transactionCount
    ) {
        public long safeAmount() {
            return totalAmount == null ? 0L : totalAmount;
        }

        public long safeCount() {
            return transactionCount == null ? 0L : transactionCount;
        }
    }
}
