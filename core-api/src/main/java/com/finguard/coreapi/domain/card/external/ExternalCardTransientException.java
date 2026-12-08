package com.finguard.coreapi.domain.card.external;

/**
 * 외부 카드사 5xx 응답 또는 일시적 네트워크 오류를 표현하는 내부 예외.
 * Resilience4j CircuitBreaker 실패 집계 및 조회 전용 Retry 대상으로 사용되며,
 * 경계({@link ExternalCardResilienceExecutor})에서 표준 {@code BusinessException(EXTERNAL_CARD_API_ERROR)}로 변환된다.
 */
public class ExternalCardTransientException extends RuntimeException {

    public ExternalCardTransientException(String message) {
        super(message);
    }

    public ExternalCardTransientException(String message, Throwable cause) {
        super(message, cause);
    }
}
