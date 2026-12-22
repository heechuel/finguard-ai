package com.finguard.coreapi.domain.card.external;

import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

/**
 * 이질적인 외부 카드사 A/B 응답을 FinGuard 표준 도메인 모델로 정규화한 거래내역 레코드.
 * DB 컬럼 제약(VARCHAR 길이, NOT NULL, amount >= 0)을 생성 경계에서 검증해 독성 페이로드 배치 롤백을 차단한다.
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

    public static final int MAX_EXTERNAL_TX_ID_LENGTH = 100;
    public static final int MAX_MERCHANT_NAME_LENGTH = 100;
    public static final int MAX_CURRENCY_LENGTH = 10;

    public ExternalTransaction {
        if (externalTxId == null || externalTxId.isBlank() || externalTxId.length() > MAX_EXTERNAL_TX_ID_LENGTH) {
            throw new IllegalArgumentException("externalTxId는 1~100자의 비공백 문자열이어야 합니다.");
        }
        if (merchantName == null || merchantName.isBlank() || merchantName.length() > MAX_MERCHANT_NAME_LENGTH) {
            throw new IllegalArgumentException("merchantName은 1~100자의 비공백 문자열이어야 합니다.");
        }
        if (category == null) {
            throw new IllegalArgumentException("category는 필수입니다.");
        }
        if (amount < 0L) {
            throw new IllegalArgumentException("amount는 0 이상이어야 합니다.");
        }
        if (currency == null || currency.isBlank() || currency.length() > MAX_CURRENCY_LENGTH) {
            throw new IllegalArgumentException("currency는 1~10자의 비공백 문자열이어야 합니다.");
        }
        if (status == null) {
            throw new IllegalArgumentException("status는 필수입니다.");
        }
        if (transactedAt == null) {
            throw new IllegalArgumentException("transactedAt은 필수입니다.");
        }
    }

    /**
     * 외부 카드사 원시 거래 항목을 검증·정규화한다. 스키마 제약 위반 시 예외를 던지지 않고 빈 Optional을 반환해
     * 단일 독성 레코드가 전체 정상 배치를 롤백시키지 않도록 격리한다.
     */
    public static Optional<ExternalTransaction> validateAndCreate(
            String rawExternalTxId,
            String rawMerchantName,
            String rawCategory,
            Long rawAmount,
            String rawCurrency,
            String rawStatus,
            Instant transactedAt
    ) {
        if (rawExternalTxId == null || rawExternalTxId.isBlank()) {
            return Optional.empty();
        }
        String externalTxId = rawExternalTxId.trim();
        if (externalTxId.length() > MAX_EXTERNAL_TX_ID_LENGTH) {
            return Optional.empty();
        }

        if (rawMerchantName == null || rawMerchantName.isBlank()) {
            return Optional.empty();
        }
        String merchantName = rawMerchantName.trim();
        if (merchantName.length() > MAX_MERCHANT_NAME_LENGTH) {
            return Optional.empty();
        }

        if (rawAmount == null || rawAmount < 0L) {
            return Optional.empty();
        }
        if (transactedAt == null) {
            return Optional.empty();
        }

        String normalizedCurrency = normalizeCurrency(rawCurrency);
        if (normalizedCurrency.length() > MAX_CURRENCY_LENGTH) {
            return Optional.empty();
        }

        return Optional.of(new ExternalTransaction(
                externalTxId,
                merchantName,
                parseCategory(rawCategory),
                rawAmount,
                normalizedCurrency,
                parseStatus(rawStatus),
                transactedAt
        ));
    }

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
