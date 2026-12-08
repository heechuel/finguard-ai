package com.finguard.coreapi.domain.card.external;

import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 카드사 B (이질적 필드명 + 오프셋 page/limit 페이징) 외부 연동 어댑터.
 * 카드사 B 전용 스펙({@code /auth/check}, {@code /approvals})을 FinGuard 표준 도메인 모델로 변환한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CardBAdapter implements CardCompanyAdapter {

    private static final String CARD_TOKEN_HEADER = "X-Card-Token";
    private static final int MAX_PAGE_GUARD = 1_000;

    private final RestClient mockCardRestClient;
    private final ExternalCardProperties properties;
    private final ExternalCardResilienceExecutor resilienceExecutor;

    @Override
    public CardCompany supportedCompany() {
        return CardCompany.CARD_B;
    }

    @Override
    public VerifiedCardInfo verifyCard(String plainCardToken) {
        return resilienceExecutor.executeWithoutRetry(CardCompany.CARD_B, "check", () -> {
            try {
                CardBCheckApiResponse response = mockCardRestClient.post()
                        .uri("/mock/card-b/auth/check")
                        .header(CARD_TOKEN_HEADER, plainCardToken)
                        .retrieve()
                        .body(CardBCheckApiResponse.class);

                if (response == null || !"OK".equalsIgnoreCase(response.resultCode())) {
                    throw new BusinessException(ErrorCode.INVALID_CARD_TOKEN);
                }
                return new VerifiedCardInfo(CardCompany.CARD_B, response.productName(), response.maskedNo());
            } catch (RestClientResponseException ex) {
                throw translateHttpError("check", ex);
            } catch (RestClientException | java.util.concurrent.CancellationException ex) {
                throw translateClientError("check", ex);
            }
        });
    }

    @Override
    public List<ExternalTransaction> fetchTransactions(String plainCardToken, Instant from, Instant to) {
        List<ExternalTransaction> collected = new ArrayList<>();
        int limit = properties.syncPageSize();

        for (int page = 0; page < MAX_PAGE_GUARD; page++) {
            CardBApprovalsApiResponse response = requestPage(plainCardToken, from, to, page, limit);
            if (response == null || response.approvals() == null || response.approvals().isEmpty()) {
                break;
            }
            for (CardBApprovalApiItem item : response.approvals()) {
                collected.add(toExternalTransaction(item));
            }
            if (!response.hasMore()) {
                break;
            }
        }
        return collected;
    }

    private CardBApprovalsApiResponse requestPage(
            String plainCardToken,
            Instant since,
            Instant until,
            int page,
            int limit
    ) {
        return resilienceExecutor.executeReadWithRetry(CardCompany.CARD_B, "approvals", () -> {
            try {
                return mockCardRestClient.get()
                        .uri(uriBuilder -> uriBuilder
                                .path("/mock/card-b/approvals")
                                .queryParamIfPresent("since", Optional.ofNullable(since))
                                .queryParamIfPresent("until", Optional.ofNullable(until))
                                .queryParam("page", page)
                                .queryParam("limit", limit)
                                .build())
                        .header(CARD_TOKEN_HEADER, plainCardToken)
                        .retrieve()
                        .body(CardBApprovalsApiResponse.class);
            } catch (RestClientResponseException ex) {
                throw translateHttpError("approvals", ex);
            } catch (RestClientException | java.util.concurrent.CancellationException ex) {
                throw translateClientError("approvals", ex);
            }
        });
    }

    private RuntimeException translateHttpError(String action, RestClientResponseException ex) {
        int status = ex.getStatusCode().value();
        if (status == HttpStatus.UNAUTHORIZED.value() || status == HttpStatus.FORBIDDEN.value()) {
            log.warn("카드사 B 인증 거부: action={}, status={}", action, status);
            return new BusinessException(ErrorCode.INVALID_CARD_TOKEN);
        }
        log.warn("카드사 B API 오류 응답: action={}, status={}", action, status);
        return new ExternalCardTransientException("카드사 B API 오류 응답: status=" + status, ex);
    }

    private RuntimeException translateClientError(String action, RuntimeException ex) {
        if (ExternalCardResilienceExecutor.isTimeoutException(ex)) {
            log.warn("카드사 B 호출 타임아웃: action={}, type={}", action, ex.getClass().getSimpleName());
            return new ExternalCardTimeoutException("카드사 B 호출 타임아웃: action=" + action, ex);
        }
        log.warn("카드사 B 통신 오류: action={}, type={}", action, ex.getClass().getSimpleName());
        return new ExternalCardTransientException("카드사 B 통신 오류: action=" + action, ex);
    }

    private static ExternalTransaction toExternalTransaction(CardBApprovalApiItem item) {
        return new ExternalTransaction(
                item.approvalNo(),
                item.storeName(),
                ExternalTransaction.parseCategory(item.mccCategory()),
                item.approvedAmount(),
                ExternalTransaction.normalizeCurrency(item.currencyCode()),
                ExternalTransaction.parseStatus(item.approvalStatus()),
                item.transactedAt()
        );
    }

    private record CardBCheckApiResponse(
            String resultCode,
            String issuer,
            String productName,
            String maskedNo
    ) {
    }

    private record CardBApprovalApiItem(
            String approvalNo,
            String storeName,
            String mccCategory,
            long approvedAmount,
            String currencyCode,
            String approvalStatus,
            Instant transactedAt
    ) {
    }

    private record CardBApprovalsApiResponse(
            List<CardBApprovalApiItem> approvals,
            int page,
            int limit,
            int totalCount,
            boolean hasMore
    ) {
    }
}
