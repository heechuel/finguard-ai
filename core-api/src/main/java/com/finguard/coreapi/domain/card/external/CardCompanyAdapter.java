package com.finguard.coreapi.domain.card.external;

import com.finguard.coreapi.domain.card.entity.CardCompany;
import java.time.Instant;
import java.util.List;

/**
 * 외부 카드사별 이질적 API 스펙(엔드포인트, 페이징 방식, 응답 필드명)을 추상화하는 Adapter 인터페이스.
 */
public interface CardCompanyAdapter {

    CardCompany supportedCompany();

    /**
     * 카드 식별 토큰의 유효성을 외부 카드사에 검증하고 마스킹 카드 메타 정보를 반환한다.
     */
    VerifiedCardInfo verifyCard(Long userId, String plainCardToken);

    /**
     * 지정 기간(from ~ to, UTC)의 카드 거래내역을 외부 카드사 페이징 스펙에 맞춰 전량 수집한다.
     */
    List<ExternalTransaction> fetchTransactions(Long userId, String plainCardToken, Instant from, Instant to);
}
