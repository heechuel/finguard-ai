package com.finguard.mockcard.dto;

import com.finguard.mockcard.domain.MockCardAccount;
import com.finguard.mockcard.domain.MockTransactionRecord;
import java.time.Instant;
import java.util.List;

/**
 * 카드사 B (이질적 필드명 + 오프셋 페이지) 응답 DTO 모음.
 * 향후 core-api의 Adapter 패턴으로 카드사 A/B 스펙 차이를 정규화한다.
 */
public final class CardBDtos {

    private CardBDtos() {
    }

    public record CardBCheckResponse(
            String resultCode,
            String issuer,
            String productName,
            String maskedNo
    ) {
        public static CardBCheckResponse from(MockCardAccount account) {
            return new CardBCheckResponse(
                    account.active() ? "OK" : "INACTIVE",
                    account.cardCompany().name(),
                    account.cardName(),
                    account.maskedCardNumber()
            );
        }
    }

    public record CardBApprovalItem(
            String approvalNo,
            String storeName,
            String mccCategory,
            long approvedAmount,
            String currencyCode,
            String approvalStatus,
            Instant transactedAt
    ) {
        public static CardBApprovalItem from(MockTransactionRecord record) {
            return new CardBApprovalItem(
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

    public record CardBApprovalsResponse(
            List<CardBApprovalItem> approvals,
            int page,
            int limit,
            int totalCount,
            boolean hasMore
    ) {
    }
}
