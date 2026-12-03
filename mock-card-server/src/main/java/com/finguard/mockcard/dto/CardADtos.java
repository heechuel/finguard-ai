package com.finguard.mockcard.dto;

import com.finguard.mockcard.domain.MockCardAccount;
import com.finguard.mockcard.domain.MockTransactionRecord;
import java.time.Instant;
import java.util.List;

/**
 * 카드사 A (표준 REST + 커서 페이징) 응답 DTO 모음.
 */
public final class CardADtos {

    private CardADtos() {
    }

    public record CardAVerifyResponse(
            boolean valid,
            String cardCompany,
            String cardName,
            String maskedCardNumber
    ) {
        public static CardAVerifyResponse from(MockCardAccount account) {
            return new CardAVerifyResponse(
                    account.active(),
                    account.cardCompany().name(),
                    account.cardName(),
                    account.maskedCardNumber()
            );
        }
    }

    public record CardATransactionItem(
            String txId,
            String merchantName,
            String category,
            long amount,
            String currency,
            String status,
            Instant approvedAt
    ) {
        public static CardATransactionItem from(MockTransactionRecord record) {
            return new CardATransactionItem(
                    record.externalTxId(),
                    record.merchantName(),
                    record.category(),
                    record.amount(),
                    record.currency(),
                    record.status(),
                    record.transactedAt()
            );
        }
    }

    public record CardATransactionsResponse(
            List<CardATransactionItem> items,
            String nextCursor,
            boolean hasNext
    ) {
    }
}
