package com.finguard.coreapi.domain.card.external;

/**
 * 외부 카드사 Read/Connect Timeout 전용 예외.
 * CircuitBreaker 실패율에는 즉시 반영되지만, 지연 과부하 상태에서의 Retry Storm을 막기 위해 Retry 대상에서는 제외된다.
 */
public class ExternalCardTimeoutException extends ExternalCardTransientException {

    public ExternalCardTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
