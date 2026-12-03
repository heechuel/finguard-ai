package com.finguard.coreapi.domain.transaction.entity;

import com.finguard.coreapi.domain.card.entity.CardConnection;
import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.global.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 카드 거래내역 엔티티 ({@code transactions}).
 * 대량 배치 적재는 {@code JdbcTemplate}을 사용하고, 단건 조회·분석 및 도메인 모델은 본 엔티티로 매핑한다.
 */
@Getter
@Entity
@Table(
        name = "transactions",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_transactions_card_external",
                        columnNames = {"card_connection_id", "external_tx_id"}
                )
        }
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Transaction extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "card_connection_id", nullable = false)
    private CardConnection cardConnection;

    @Column(name = "external_tx_id", nullable = false, length = 100)
    private String externalTxId;

    @Column(name = "merchant_name", nullable = false, length = 100)
    private String merchantName;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 30)
    private TransactionCategory category;

    @Column(name = "amount", nullable = false)
    private long amount;

    @Column(name = "currency", nullable = false, length = 10)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private TransactionStatus status;

    @Column(name = "transacted_at", nullable = false)
    private Instant transactedAt;

    private Transaction(
            User user,
            CardConnection cardConnection,
            String externalTxId,
            String merchantName,
            TransactionCategory category,
            long amount,
            String currency,
            TransactionStatus status,
            Instant transactedAt
    ) {
        if (amount < 0) {
            throw new IllegalArgumentException("거래 금액은 0 이상이어야 합니다.");
        }
        this.user = user;
        this.cardConnection = cardConnection;
        this.externalTxId = externalTxId;
        this.merchantName = merchantName;
        this.category = category;
        this.amount = amount;
        this.currency = currency;
        this.status = status;
        this.transactedAt = transactedAt;
    }

    public static Transaction create(
            User user,
            CardConnection cardConnection,
            String externalTxId,
            String merchantName,
            TransactionCategory category,
            long amount,
            String currency,
            TransactionStatus status,
            Instant transactedAt
    ) {
        return new Transaction(
                user,
                cardConnection,
                externalTxId,
                merchantName,
                category,
                amount,
                currency,
                status,
                transactedAt
        );
    }

    public void cancel() {
        this.status = TransactionStatus.CANCELED;
    }
}
