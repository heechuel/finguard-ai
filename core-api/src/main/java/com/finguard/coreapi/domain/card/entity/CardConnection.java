package com.finguard.coreapi.domain.card.entity;

import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.global.entity.BaseTimeEntity;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 외부 카드사 연동 정보 엔티티 ({@code card_connections}).
 * 민감 필드(encryptedCardToken, tokenFingerprint)의 로그·응답 노출을 막기 위해 {@code @ToString}을 금지한다.
 */
@Getter
@Entity
@Table(
        name = "card_connections",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_card_connections_user_fingerprint",
                        columnNames = {"user_id", "token_fingerprint"}
                )
        },
        indexes = {
                @Index(
                        name = "idx_card_connections_fingerprint_status",
                        columnList = "token_fingerprint, status"
                )
        }
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CardConnection extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Enumerated(EnumType.STRING)
    @Column(name = "card_company", nullable = false, length = 30)
    private CardCompany cardCompany;

    @Column(name = "card_alias", nullable = false, length = 50)
    private String cardAlias;

    @Column(name = "masked_card_number", nullable = false, length = 30)
    private String maskedCardNumber;

    @Column(name = "encrypted_card_token", nullable = false, length = 512)
    private String encryptedCardToken;

    @Column(name = "token_fingerprint", nullable = false, length = 64)
    private String tokenFingerprint;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private CardConnectionStatus status;

    @Column(name = "last_synced_at")
    private Instant lastSyncedAt;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    private CardConnection(
            User user,
            CardCompany cardCompany,
            String cardAlias,
            String maskedCardNumber,
            String encryptedCardToken,
            String tokenFingerprint
    ) {
        this.user = user;
        this.cardCompany = cardCompany;
        this.cardAlias = cardAlias;
        this.maskedCardNumber = maskedCardNumber;
        this.encryptedCardToken = encryptedCardToken;
        this.tokenFingerprint = tokenFingerprint;
        this.status = CardConnectionStatus.ACTIVE;
    }

    public static CardConnection connect(
            User user,
            CardCompany cardCompany,
            String cardAlias,
            String maskedCardNumber,
            String encryptedCardToken,
            String tokenFingerprint
    ) {
        return new CardConnection(
                user,
                cardCompany,
                cardAlias,
                maskedCardNumber,
                encryptedCardToken,
                tokenFingerprint
        );
    }

    public void markSynced(Instant syncedAt) {
        if (this.status == CardConnectionStatus.DISCONNECTED) {
            throw new BusinessException(ErrorCode.CARD_CONNECTION_DISCONNECTED);
        }
        if (this.lastSyncedAt == null || (syncedAt != null && syncedAt.isAfter(this.lastSyncedAt))) {
            this.lastSyncedAt = syncedAt;
        }
        this.status = CardConnectionStatus.ACTIVE;
    }

    public void markSyncFailed() {
        if (this.status == CardConnectionStatus.DISCONNECTED) {
            return;
        }
        this.status = CardConnectionStatus.SYNC_FAILED;
    }

    public void disconnect() {
        this.status = CardConnectionStatus.DISCONNECTED;
    }

    public void reconnect(String cardAlias, String maskedCardNumber, String encryptedCardToken) {
        this.cardAlias = cardAlias;
        this.maskedCardNumber = maskedCardNumber;
        this.encryptedCardToken = encryptedCardToken;
        this.status = CardConnectionStatus.ACTIVE;
    }
}
