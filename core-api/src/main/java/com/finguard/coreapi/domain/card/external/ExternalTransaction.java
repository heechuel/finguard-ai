package com.finguard.coreapi.domain.card.external;

import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import java.time.Instant;
import java.util.Locale;

/**
 * 이질적인 외부 카드사 A/B 응답을 FinGuard 표준 도메인 모델로 정규화한 거래내역 레코드.
 */
public record ExternalTransaction(
        String externalTxId,
        String merchantName,
        TransactionCategory category,
        long amount,
        String currency,
        TransactionStatus status,
        Instant transactedAt
) {

    public static TransactionCategory parseCategory(String rawCategory) {
        if (rawCategory == null || rawCategory.isBlank()) {
            return TransactionCategory.ETC;
        }
        try {
            return TransactionCategory.valueOf(rawCategory.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return TransactionCategory.ETC;
        }
    }

    public static TransactionStatus parseStatus(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return TransactionStatus.APPROVED;
        }
        try {
            return TransactionStatus.valueOf(rawStatus.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return TransactionStatus.APPROVED;
        }
    }

    public static String normalizeCurrency(String rawCurrency) {
        if (rawCurrency == null || rawCurrency.isBlank()) {
            return "KRW";
        }
        return rawCurrency.trim().toUpperCase(Locale.ROOT);
    }
}
