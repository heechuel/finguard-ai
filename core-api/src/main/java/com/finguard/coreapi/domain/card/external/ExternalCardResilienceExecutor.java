package com.finguard.coreapi.domain.card.external;

import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 카드사별 독립 Resilience4j 격리 실행기 (CircuitBreaker / Retry / Bulkhead) + 사용자별 동시 호출 공정성 제한.
 *
 * <p>설계 원칙:
 * <ul>
 *   <li>카드사별 인스턴스({@code cardA}, {@code cardB})를 분리해 한 카드사 장애가 타 카드사로 전파되지 않도록 격리한다.</li>
 *   <li>단일 사용자가 전역 Bulkhead 슬롯을 독점해 타 테넌트를 기아(Starvation)시키지 않도록 사용자별 동시 호출 상한을 선행 적용한다.</li>
 *   <li>실행 순서: {@code Per-User Slot -> CircuitBreaker(바깥) -> Retry(조회 전용) -> Bulkhead(안쪽) -> RestClient}.
 *       서킷 OPEN 시 Retry 없이 즉시 Fail-Fast하며, 일시적 503은 Retry 복구 후 성공으로 기록한다.</li>
 *   <li>AOP 자기호출(self-invocation) 함정을 피하기 위해 Registry 기반 명시적 데코레이션을 사용한다.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ExternalCardResilienceExecutor {

    private final CircuitBreakerRegistry circuitBreakerRegistry;
    private final BulkheadRegistry bulkheadRegistry;
    private final RetryRegistry retryRegistry;
    private final ExternalCardProperties properties;

    private final ConcurrentHashMap<String, AtomicInteger> activeCallsByUser = new ConcurrentHashMap<>();

    /**
     * 카드 검증 등 비재시도(No-Retry) 보호 호출: Per-User Slot -> CircuitBreaker -> Bulkhead -> HTTP.
     */
    public <T> T executeWithoutRetry(CardCompany company, String action, Supplier<T> supplier) {
        return executeWithoutRetry(company, null, action, supplier);
    }

    public <T> T executeWithoutRetry(CardCompany company, Long userId, String action, Supplier<T> supplier) {
        String instanceName = resolveInstanceName(company);
        CircuitBreaker circuitBreaker = circuitBreakerRegistry.circuitBreaker(instanceName);
        Bulkhead bulkhead = bulkheadRegistry.bulkhead(instanceName);

        Supplier<T> protectedCall = CircuitBreaker.decorateSupplier(
                circuitBreaker,
                Bulkhead.decorateSupplier(bulkhead, supplier)
        );
        return executeWithUserFairness(company, userId, action, protectedCall);
    }

    /**
     * 거래내역 조회 등 멱등 READ 보호 호출: Per-User Slot -> CircuitBreaker -> Retry -> Bulkhead -> HTTP.
     */
    public <T> T executeReadWithRetry(CardCompany company, String action, Supplier<T> supplier) {
        return executeReadWithRetry(company, null, action, supplier);
    }

    public <T> T executeReadWithRetry(CardCompany company, Long userId, String action, Supplier<T> supplier) {
        String instanceName = resolveInstanceName(company);
        CircuitBreaker circuitBreaker = circuitBreakerRegistry.circuitBreaker(instanceName);
        Retry retry = retryRegistry.retry(instanceName);
        Bulkhead bulkhead = bulkheadRegistry.bulkhead(instanceName);

        Supplier<T> protectedCall = CircuitBreaker.decorateSupplier(
                circuitBreaker,
                Retry.decorateSupplier(
                        retry,
                        Bulkhead.decorateSupplier(bulkhead, supplier)
                )
        );
        return executeWithUserFairness(company, userId, action, protectedCall);
    }

    public static String resolveInstanceName(CardCompany company) {
        return switch (company) {
            case CARD_A -> "cardA";
            case CARD_B -> "cardB";
        };
    }

    public static boolean isTimeoutException(Throwable throwable) {
        Throwable cursor = throwable;
        while (cursor != null) {
            if (cursor instanceof HttpTimeoutException
                    || cursor instanceof SocketTimeoutException
                    || cursor instanceof java.util.concurrent.CancellationException) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

    private <T> T executeWithUserFairness(
            CardCompany company,
            Long userId,
            String action,
            Supplier<T> protectedCall
    ) {
        if (userId == null) {
            return executeAndTranslate(company, action, protectedCall);
        }
        String slotKey = company.name() + ":" + userId;
        if (!tryAcquireUserSlot(slotKey, properties.perUserMaxConcurrentCalls())) {
            log.warn("사용자별 외부 카드사 동시 요청 한도 초과: company={}, userId={}, action={}, limit={}",
                    company, userId, action, properties.perUserMaxConcurrentCalls());
            throw new BusinessException(ErrorCode.EXTERNAL_CARD_USER_CONCURRENCY_LIMIT);
        }
        try {
            return executeAndTranslate(company, action, protectedCall);
        } finally {
            releaseUserSlot(slotKey);
        }
    }

    private boolean tryAcquireUserSlot(String slotKey, int maxConcurrent) {
        AtomicBoolean acquired = new AtomicBoolean(false);
        activeCallsByUser.compute(slotKey, (key, counter) -> {
            if (counter == null) {
                acquired.set(true);
                return new AtomicInteger(1);
            }
            if (counter.get() < maxConcurrent) {
                counter.incrementAndGet();
                acquired.set(true);
            }
            return counter;
        });
        return acquired.get();
    }

    private void releaseUserSlot(String slotKey) {
        activeCallsByUser.computeIfPresent(slotKey, (key, counter) -> {
            int remaining = counter.decrementAndGet();
            return remaining <= 0 ? null : counter;
        });
    }

    private <T> T executeAndTranslate(CardCompany company, String action, Supplier<T> protectedCall) {
        try {
            return protectedCall.get();
        } catch (CallNotPermittedException ex) {
            log.warn("외부 카드사 서킷 브레이커 OPEN 차단(Fail-Fast): company={}, action={}", company, action);
            throw new BusinessException(ErrorCode.EXTERNAL_CARD_CIRCUIT_OPEN, ex);
        } catch (BulkheadFullException ex) {
            log.warn("외부 카드사 벌크헤드 동시 요청 한도 초과: company={}, action={}", company, action);
            throw new BusinessException(ErrorCode.EXTERNAL_CARD_BULKHEAD_FULL, ex);
        } catch (ExternalCardTransientException ex) {
            log.warn("외부 카드사 호출 최종 실패: company={}, action={}, type={}",
                    company, action, ex.getClass().getSimpleName());
            throw new BusinessException(ErrorCode.EXTERNAL_CARD_API_ERROR, ex);
        }
    }
}
