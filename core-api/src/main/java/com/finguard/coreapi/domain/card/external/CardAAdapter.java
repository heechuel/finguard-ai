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
 * 카드사 A (표준 REST + 커서 기반 페이징) 외부 연동 어댑터.
 * 카드 식별 토큰 평문은 {@code X-Card-Token} 헤더로만 전달하며 로그에 절대 출력하지 않는다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CardAAdapter implements CardCompanyAdapter {

    private static final String CARD_TOKEN_HEADER = "X-Card-Token";
    private static final int MAX_PAGE_GUARD = 1_000;

    private final RestClient mockCardRestClient;
    private final ExternalCardProperties properties;
    private final ExternalCardResilienceExecutor resilienceExecutor;

    @Override
    public CardCompany supportedCompany() {
        return CardCompany.CARD_A;
    }

    @Override
    public VerifiedCardInfo verifyCard(String plainCardToken) {
        return resilienceExecutor.executeWithoutRetry(CardCompany.CARD_A, "verify", () -> {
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
    public List<ExternalTransaction> fetchTransactions(String plainCardToken, Instant from, Instant to) {
        List<ExternalTransaction> collected = new ArrayList<>();
        String cursor = null;
        int pageSize = properties.syncPageSize();

        for (int page = 0; page < MAX_PAGE_GUARD; page++) {
            final String currentCursor = cursor;
            CardATransactionsApiResponse response = requestPage(plainCardToken, from, to, currentCursor, pageSize);
            if (response == null || response.items() == null || response.items().isEmpty()) {
                break;
            }
            for (CardATransactionApiItem item : response.items()) {
                collected.add(toExternalTransaction(item));
            }
            if (!response.hasNext() || response.nextCursor() == null || response.nextCursor().isBlank()) {
                break;
            }
            if (response.nextCursor().equals(currentCursor)) {
                log.warn("카드사 A 커서 페이징 진행 정체 감지: page={}", page);
                break;
            }
            cursor = response.nextCursor();
        }
        return collected;
    }

    private CardATransactionsApiResponse requestPage(
            String plainCardToken,
            Instant from,
            Instant to,
            String cursor,
            int size
    ) {
        return resilienceExecutor.executeReadWithRetry(CardCompany.CARD_A, "transactions", () -> {
            try {
                return mockCardRestClient.get()
                        .uri(uriBuilder -> uriBuilder
                                .path("/mock/card-a/transactions")
                                .queryParamIfPresent("from", Optional.ofNullable(from))
                                .queryParamIfPresent("to", Optional.ofNullable(to))
                                .queryParamIfPresent("cursor", Optional.ofNullable(cursor))
                                .queryParam("size", size)
                                .build())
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
        log.warn("카드사 A API 오류 응답: action={}, status={}", action, status);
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

    private static ExternalTransaction toExternalTransaction(CardATransactionApiItem item) {
        return new ExternalTransaction(
                item.txId(),
                item.merchantName(),
                ExternalTransaction.parseCategory(item.category()),
                item.amount(),
                ExternalTransaction.normalizeCurrency(item.currency()),
                ExternalTransaction.parseStatus(item.status()),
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
            long amount,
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
