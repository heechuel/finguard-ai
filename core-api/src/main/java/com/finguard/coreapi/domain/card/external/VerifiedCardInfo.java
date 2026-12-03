package com.finguard.coreapi.domain.card.external;

import com.finguard.coreapi.domain.card.entity.CardCompany;

/**
 * 외부 카드사 토큰 검증 성공 후 정규화된 카드 메타 정보.
 */
public record VerifiedCardInfo(
        CardCompany cardCompany,
        String cardName,
        String maskedCardNumber
) {
}
