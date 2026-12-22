package com.finguard.coreapi.domain.card.external;

import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * 카드사 A (표준 REST + 커서 기반 페이징) 외부 연동 어댑터.
 * 카드 식별 토큰 평문은 {@code X-Card-Token} 헤더로만 전달하며 로그에 절대 출력하지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CardAAdapter implements CardCompanyAdapter {

    private static final String CARD_TOKEN_HEADER = "X-Card-Token";
    private static final int MAX_CURSOR_LENGTH = 256;

    private final RestClient mockCardRestClient;
    private final ExternalCardProperties properties;
    private final ExternalCardResilienceExecutor resilienceExecutor;

    @Override
    public CardCompany supportedCompany() {
        return CardCompany.CARD_A;
    }

    @Override
    public VerifiedCardInfo verifyCard(Long userId, String plainCardToken) {
        return resilienceExecutor.executeWithoutRetry(CardCompany.CARD_A, userId, "verify", () -> {
            try {
                CardAVerifyApiResponse response = mockCardRestClient.post()
                        .uri("/mock/card-a/cards/verify")
                        .header(CARD_TOKEN_HEADER, plainCardToken)
                        .retrieve()
                        .body(CardAVerifyApiResponse.class);

                if (response == null || !response.valid()) {
                    throw new BusinessException(ErrorCode.INVALID_CARD_TOKEN);
                }
                return new VerifiedCardInfo(CardCompany.CARD_A, response.cardName(), response.maskedCardNumber());
            } catch (RestClientResponseException ex) {
                throw translateHttpError("verify", ex);
            } catch (RestClientException | java.util.concurrent.CancellationException ex) {
                throw translateClientError("verify", ex);
            }
        });
    }

    @Override
    public List<ExternalTransaction> fetchTransactions(Long userId, String plainCardToken, Instant from, Instant to) {
        List<ExternalTransaction> collected = new ArrayList<>();
        Set<String> visitedCursors = new HashSet<>();
        String cursor = null;

        int pageSize = properties.syncPageSize();
        int maxPages = properties.maxSyncPages();
        int maxPageItems = properties.maxSyncPageItems();
        int maxTotal = properties.maxSyncTotalTransactions();
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(properties.syncDeadlineMs());
        int skippedInvalidCount = 0;

        for (int page = 0; page < maxPages; page++) {
            if (System.nanoTime() > deadlineNanos) {
                log.warn("카드사 A 동기화 전체 제한 시간 초과: userId={}, page={}, collected={}",
                        userId, page, collected.size());
                throw new BusinessException(ErrorCode.EXTERNAL_CARD_API_ERROR, "외부 카드사 거래내역 동기화 제한 시간을 초과했습니다.");
            }

            final String currentCursor = cursor;
            CardATransactionsApiResponse response =
                    requestPage(userId, plainCardToken, from, to, currentCursor, pageSize);
            if (response == null || response.items() == null || response.items().isEmpty()) {
                break;
            }
            if (response.items().size() > maxPageItems) {
                log.warn("카드사 A 단일 페이지 응답 건수 상한 초과: userId={}, page={}, itemCount={}, limit={}",
                        userId, page, response.items().size(), maxPageItems);
                throw new BusinessException(ErrorCode.EXTERNAL_CARD_API_ERROR, "외부 카드사 페이지 응답 크기가 허용 상한을 초과했습니다.");
            }

            for (CardATransactionApiItem item : response.items()) {
                Optional<ExternalTransaction> validated = toExternalTransaction(item);
                if (validated.isEmpty()) {
                    skippedInvalidCount++;
                    continue;
                }
                if (collected.size() >= maxTotal) {
                    log.warn("카드사 A 단일 동기화 최대 거래 수집 건수 초과: userId={}, limit={}", userId, maxTotal);
                    throw new BusinessException(ErrorCode.EXTERNAL_CARD_API_ERROR, "단일 동기화 최대 거래 수집 건수를 초과했습니다.");
                }
                collected.add(validated.get());
            }

            if (!response.hasNext() || response.nextCursor() == null || response.nextCursor().isBlank()) {
                break;
            }
            String nextCursor = response.nextCursor();
            if (nextCursor.length() > MAX_CURSOR_LENGTH) {
                log.warn("카드사 A 비정상 커서 길이 감지: userId={}, page={}, cursorLength={}",
                        userId, page, nextCursor.length());
                throw new BusinessException(ErrorCode.EXTERNAL_CARD_API_ERROR, "외부 카드사 페이징 커서 형식이 올바르지 않습니다.");
            }
            if (!visitedCursors.add(nextCursor)) {
                log.warn("카드사 A 다단계 커서 순환 감지(무한 루프 차단): userId={}, page={}", userId, page);
                break;
            }
            if (page == maxPages - 1) {
                log.warn("카드사 A 최대 동기화 페이지 상한 도달: userId={}, maxPages={}", userId, maxPages);
                throw new BusinessException(ErrorCode.EXTERNAL_CARD_API_ERROR, "단일 동기화 최대 페이지 수 상한을 초과했습니다.");
            }
            cursor = nextCursor;
        }

        if (skippedInvalidCount > 0) {
            log.warn("카드사 A 비정상(독성) 거래 레코드 격리 스킵: userId={}, skippedCount={}, validCount={}",
                    userId, skippedInvalidCount, collected.size());
        }
        return collected;
    }

    private CardATransactionsApiResponse requestPage(
            Long userId,
            String plainCardToken,
            Instant from,
            Instant to,
            String cursor,
            int size
    ) {
        return resilienceExecutor.executeReadWithRetry(CardCompany.CARD_A, userId, "transactions", () -> {
            try {
                return mockCardRestClient.get()
                        .uri(uriBuilder -> {
                            // 외부 커서 값에 '{...}'가 포함되어도 URI 템플릿 변수로 오해석되지 않도록 Map 변수 바인딩 사용
                            Map<String, Object> uriVariables = new HashMap<>();
                            uriBuilder.path("/mock/card-a/transactions");
                            if (from != null) {
                                uriBuilder.queryParam("from", "{from}");
                                uriVariables.put("from", from.toString());
                            }
                            if (to != null) {
                                uriBuilder.queryParam("to", "{to}");
                                uriVariables.put("to", to.toString());
                            }
                            if (cursor != null) {
                                uriBuilder.queryParam("cursor", "{cursor}");
                                uriVariables.put("cursor", cursor);
                            }
                            uriBuilder.queryParam("size", "{size}");
                            uriVariables.put("size", size);
                            return uriBuilder.build(uriVariables);
                        })
                        .header(CARD_TOKEN_HEADER, plainCardToken)
                        .retrieve()
                        .body(CardATransactionsApiResponse.class);
            } catch (RestClientResponseException ex) {
                throw translateHttpError("transactions", ex);
            } catch (RestClientException | java.util.concurrent.CancellationException ex) {
                throw translateClientError("transactions", ex);
            }
        });
    }

    private RuntimeException translateHttpError(String action, RestClientResponseException ex) {
        int status = ex.getStatusCode().value();
        if (status == HttpStatus.UNAUTHORIZED.value() || status == HttpStatus.FORBIDDEN.value()) {
            log.warn("카드사 A 인증 거부: action={}, status={}", action, status);
            return new BusinessException(ErrorCode.INVALID_CARD_TOKEN);
        }
        if (status >= 400 && status < 500) {
            // 개별 사용자/요청 기인 4xx 오류는 전역 CircuitBreaker를 OPEN시키지 않도록 BusinessException으로 격리
            log.warn("카드사 A 클라이언트/요청 4xx 오류 응답(서킷 미반영): action={}, status={}", action, status);
            return new BusinessException(ErrorCode.EXTERNAL_CARD_API_ERROR, ex);
        }
        log.warn("카드사 A 서버 5xx 오류 응답: action={}, status={}", action, status);
        return new ExternalCardTransientException("카드사 A API 오류 응답: status=" + status, ex);
    }

    private RuntimeException translateClientError(String action, RuntimeException ex) {
        if (ExternalCardResilienceExecutor.isTimeoutException(ex)) {
            log.warn("카드사 A 호출 타임아웃: action={}, type={}", action, ex.getClass().getSimpleName());
            return new ExternalCardTimeoutException("카드사 A 호출 타임아웃: action=" + action, ex);
        }
        log.warn("카드사 A 통신 오류: action={}, type={}", action, ex.getClass().getSimpleName());
        return new ExternalCardTransientException("카드사 A 통신 오류: action=" + action, ex);
    }

    private static Optional<ExternalTransaction> toExternalTransaction(CardATransactionApiItem item) {
        if (item == null) {
            return Optional.empty();
        }
        return ExternalTransaction.validateAndCreate(
                item.txId(),
                item.merchantName(),
                item.category(),
                item.amount(),
                item.currency(),
                item.status(),
                item.approvedAt()
        );
    }

    private record CardAVerifyApiResponse(
            boolean valid,
            String cardCompany,
            String cardName,
            String maskedCardNumber
    ) {
    }

    private record CardATransactionApiItem(
            String txId,
            String merchantName,
            String category,
            Long amount,
            String currency,
            String status,
            Instant approvedAt
    ) {
    }

    private record CardATransactionsApiResponse(
            List<CardATransactionApiItem> items,
            String nextCursor,
            boolean hasNext
    ) {
    }
}
