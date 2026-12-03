package com.finguard.coreapi.domain.card.dto;

import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.domain.card.entity.CardConnection;
import com.finguard.coreapi.domain.card.entity.CardConnectionStatus;
import java.time.Instant;

/**
 * 연동 카드 정보 응답 DTO.
 * 암호화된 카드 토큰 및 토큰 지문은 보안상 응답에 포함하지 않는다.
 */
public record CardConnectionResponse(
        Long connectionId,
        CardCompany cardCompany,
        String cardAlias,
        String maskedCardNumber,
        CardConnectionStatus status,
        Instant lastSyncedAt,
        Instant createdAt
) {
    public static CardConnectionResponse from(CardConnection connection) {
        return new CardConnectionResponse(
                connection.getId(),
                connection.getCardCompany(),
                connection.getCardAlias(),
                connection.getMaskedCardNumber(),
                connection.getStatus(),
                connection.getLastSyncedAt(),
                connection.getCreatedAt()
        );
    }
}
