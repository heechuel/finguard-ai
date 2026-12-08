package com.finguard.coreapi.domain.transaction.dto;

import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import java.time.Instant;

/**
 * 거래내역 목록 조회 항목 DTO (QueryDSL Projections.constructor 직접 프로젝션용).
 * {@code card_connections}와 단일 JOIN으로 카드사/별칭을 함께 조회해 N+1 쿼리를 차단한다.
 */
public record TransactionSummaryResponse(
        Long transactionId,
        Long cardConnectionId,
        CardCompany cardCompany,
        String cardAlias,
        String externalTxId,
        String merchantName,
        TransactionCategory category,
        Long amount,
        String currency,
        TransactionStatus status,
        Instant transactedAt
) {
}
