package com.finguard.coreapi.domain.card.external;

import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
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

    private final RestClient mockCardRestClient;
    private final ExternalCardProperties properties;
    private final ExternalCardResilienceExecutor resilienceExecutor;

    @Override
    public CardCompany supportedCompany() {
        return CardCompany.CARD_B;
    }

    @Override
    public VerifiedCardInfo verifyCard(Long userId, String plainCardToken) {
        return resilienceExecutor.executeWithoutRetry(CardCompany.CARD_B, userId, "check", () -> {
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
    public List<ExternalTransaction> fetchTransactions(Long userId, String plainCardToken, Instant from, Instant to) {
        List<ExternalTransaction> collected = new ArrayList<>();
        int limit = properties.syncPageSize();
        int maxPages = properties.maxSyncPages();
        int maxPageItems = properties.maxSyncPageItems();
        int maxTotal = properties.maxSyncTotalTransactions();
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(properties.syncDeadlineMs());
        int skippedInvalidCount = 0;

        for (int page = 0; page < maxPages; page++) {
            if (System.nanoTime() > deadlineNanos) {
                log.warn("카드사 B 동기화 전체 제한 시간 초과: userId={}, page={}, collected={}",
                        userId, page, collected.size());
                throw new BusinessException(ErrorCode.EXTERNAL_CARD_API_ERROR, "외부 카드사 거래내역 동기화 제한 시간을 초과했습니다.");
            }

            CardBApprovalsApiResponse response = requestPage(userId, plainCardToken, from, to, page, limit);
            if (response == null || response.approvals() == null || response.approvals().isEmpty()) {
                break;
            }
            if (response.approvals().size() > maxPageItems) {
                log.warn("카드사 B 단일 페이지 응답 건수 상한 초과: userId={}, page={}, itemCount={}, limit={}",
                        userId, page, response.approvals().size(), maxPageItems);
                throw new BusinessException(ErrorCode.EXTERNAL_CARD_API_ERROR, "외부 카드사 페이지 응답 크기가 허용 상한을 초과했습니다.");
            }

            for (CardBApprovalApiItem item : response.approvals()) {
                Optional<ExternalTransaction> validated = toExternalTransaction(item);
                if (validated.isEmpty()) {
                    skippedInvalidCount++;
                    continue;
                }
                if (collected.size() >= maxTotal) {
                    log.warn("카드사 B 단일 동기화 최대 거래 수집 건수 초과: userId={}, limit={}", userId, maxTotal);
                    throw new BusinessException(ErrorCode.EXTERNAL_CARD_API_ERROR, "단일 동기화 최대 거래 수집 건수를 초과했습니다.");
                }
                collected.add(validated.get());
            }

            if (!response.hasMore()) {
                break;
            }
            if (page == maxPages - 1) {
                log.warn("카드사 B 최대 동기화 페이지 상한 도달: userId={}, maxPages={}", userId, maxPages);
                throw new BusinessException(ErrorCode.EXTERNAL_CARD_API_ERROR, "단일 동기화 최대 페이지 수 상한을 초과했습니다.");
            }
        }

        if (skippedInvalidCount > 0) {
            log.warn("카드사 B 비정상(독성) 거래 레코드 격리 스킵: userId={}, skippedCount={}, validCount={}",
                    userId, skippedInvalidCount, collected.size());
        }
        return collected;
    }

    private CardBApprovalsApiResponse requestPage(
            Long userId,
            String plainCardToken,
            Instant since,
            Instant until,
            int page,
            int limit
    ) {
        return resilienceExecutor.executeReadWithRetry(CardCompany.CARD_B, userId, "approvals", () -> {
            try {
                return mockCardRestClient.get()
                        .uri(uriBuilder -> {
                            Map<String, Object> uriVariables = new HashMap<>();
                            uriBuilder.path("/mock/card-b/approvals");
                            if (since != null) {
                                uriBuilder.queryParam("since", "{since}");
                                uriVariables.put("since", since.toString());
                            }
                            if (until != null) {
                                uriBuilder.queryParam("until", "{until}");
                                uriVariables.put("until", until.toString());
                            }
                            uriBuilder.queryParam("page", "{page}");
                            uriVariables.put("page", page);
                            uriBuilder.queryParam("limit", "{limit}");
                            uriVariables.put("limit", limit);
                            return uriBuilder.build(uriVariables);
                        })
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
        if (status >= 400 && status < 500) {
            log.warn("카드사 B 클라이언트/요청 4xx 오류 응답(서킷 미반영): action={}, status={}", action, status);
            return new BusinessException(ErrorCode.EXTERNAL_CARD_API_ERROR, ex);
        }
        log.warn("카드사 B 서버 5xx 오류 응답: action={}, status={}", action, status);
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

    private static Optional<ExternalTransaction> toExternalTransaction(CardBApprovalApiItem item) {
        if (item == null) {
            return Optional.empty();
        }
        return ExternalTransaction.validateAndCreate(
                item.approvalNo(),
                item.storeName(),
                item.mccCategory(),
                item.approvedAmount(),
                item.currencyCode(),
                item.approvalStatus(),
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
            Long approvedAmount,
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
