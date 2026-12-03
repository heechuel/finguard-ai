package com.finguard.coreapi.domain.card.dto;

import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.domain.card.entity.CardConnectionStatus;
import java.time.Instant;

/**
 * 카드 거래내역 증분 동기화 결과 응답 DTO.
 */
public record CardSyncResponse(
        Long connectionId,
        CardCompany cardCompany,
        CardConnectionStatus status,
        Instant syncedFrom,
        Instant syncedTo,
        int fetchedCount,
        int insertedCount,
        int skippedOrUpdatedCount,
        Instant lastSyncedAt
) {
}
