package com.finguard.mockcard.service;

import com.finguard.mockcard.domain.FaultInjectionPolicy;
import com.finguard.mockcard.domain.MockCardCompany;
import com.finguard.mockcard.exception.MockCardException;
import com.finguard.mockcard.store.InMemoryCardStore;
import java.util.concurrent.ThreadLocalRandom;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 카드사별 지연(delayMs) 및 강제/확률 장애를 적용하는 장애 시뮬레이터.
 * 3주차 Resilience4j(CircuitBreaker/Timeout/Bulkhead) Before/After 실험에 활용한다.
 */
@Component
@RequiredArgsConstructor
public class FaultInjector {

    private final InMemoryCardStore store;

    public void apply(MockCardCompany company) {
        FaultInjectionPolicy policy = store.getFaultPolicy(company);

        if (policy.delayMs() > 0) {
            try {
                Thread.sleep(policy.delayMs());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new MockCardException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "MOCK_INTERRUPTED",
                        "외부 카드사 응답 대기 중 인터럽트가 발생했습니다."
                );
            }
        }

        if (policy.forceStatusCode() != null) {
            HttpStatus status = HttpStatus.resolve(policy.forceStatusCode());
            HttpStatus effectiveStatus = (status != null) ? status : HttpStatus.SERVICE_UNAVAILABLE;
            throw new MockCardException(
                    effectiveStatus,
                    "MOCK_FORCED_FAILURE",
                    company.name() + " 강제 장애 시뮬레이션 응답 (" + effectiveStatus.value() + ")"
            );
        }

        if (policy.failureRate() > 0.0 && ThreadLocalRandom.current().nextDouble() < policy.failureRate()) {
            throw new MockCardException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    "MOCK_RANDOM_FAILURE",
                    company.name() + " 일시적 외부 카드사 장애가 발생했습니다."
            );
        }
    }
}
