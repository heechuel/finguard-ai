# FinGuard AI — 외부 카드사 지연·장애 격리 벤치마크 리포트 (Resilience4j Before vs After)

> **실험 목적**: 외부 카드사(`mock-card-server`)에 지연(3.5초) 및 연속 503 장애를 주입했을 때, 타임아웃·격리 미적용 상태(`Before`)에서 발생하는 응답 지연·장애 전파를 정량 측정하고, Spring `RestClient` 타임아웃 + 카드사별 독립 Resilience4j(CircuitBreaker / Retry / Bulkhead) 적용 후(`After`)의 Fail-Fast 및 장애 격리 효과를 실측 비교한다.

---

## 1. 실험 환경 및 장애 시나리오

| 항목 | 구성 |
|---|---|
| **대상 서버** | `core-api` (port 8080, Java 21 / Spring Boot 3.4.3 / HikariCP max 10) + `mock-card-server` (port 8081, 인메모리 `FaultInjector`) |
| **DB / Cache** | MySQL 8.0 (`finguard-mysql`), Redis 7 (`finguard-redis`) |
| **벤치마크 스크립트** | `scripts/benchmark/measure_resilience.py` (`PUT /mock/admin/faults/CARD_A`로 런타임 장애 주입) |
| **시나리오 S1** | `CARD_A` 연속 503 장애 (`delayMs=800`, `forceStatusCode=503`) — 15건 순차 동기화 요청 |
| **시나리오 S2** | `CARD_A` 심각 지연 장애 (`delayMs=3500`, `forceStatusCode=null`) — 동시 10스레드 × 총 20건 동기화 요청 |
| **시나리오 S3** | `CARD_A` 장애(서킷 `OPEN`) 상태에서 `CARD_B` 정상 동기화 10건 (카드사별 장애 격리 검증) |

---

## 2. 적용한 장애 격리 아키텍처 (`After`)

### 2.1 `RestClient` 명시적 타임아웃 (`ExternalCardClientConfig`)
- Java 21 내장 `HttpClient` 기반 `JdkClientHttpRequestFactory`에 **`connectTimeout = 1,000ms`**, **`readTimeout = 2,000ms`**를 명시 설정했다.
- 외부 API 호출은 여전히 `@Transactional` 밖에서 실행해 외부 지연 중 DB 커넥션을 점유하지 않도록 가드레일을 유지했다.

### 2.2 카드사별 독립 Resilience4j 격리 (`ExternalCardResilienceExecutor`)
- 카드사별 독립 인스턴스(`cardA`, `cardB`)를 분리하고, AOP 자기호출(self-invocation) 함정을 배제하기 위해 `CircuitBreakerRegistry` / `RetryRegistry` / `BulkheadRegistry` 기반 명시적 데코레이션을 적용했다.
- **실행 순서 (바깥 → 안쪽)**:
  - **거래내역 조회(멱등 READ)**: `CircuitBreaker` → `Retry(maxAttempts=2, 150ms)` → `Bulkhead(maxConcurrentCalls=5, maxWait=0ms)` → `RestClient`
  - **카드 검증(POST)**: `CircuitBreaker` → `Bulkhead` → `RestClient` (비재시도)
- **핵심 설계 근거**:
  1. **`CircuitBreaker`를 `Retry` 바깥에 배치**: 서킷이 `OPEN`이면 불필요한 재시도 없이 즉시 Fail-Fast(`503 CARD_CIRCUIT_OPEN`)하며, 일시적 1회 503이 `Retry`로 복구되면 서킷 실패율에 누적되지 않는다.
  2. **예외 정밀 분리**:
     - `401/403` 사용자 토큰 오입력(`BusinessException(INVALID_CARD_TOKEN)`)은 `CircuitBreaker`와 `Retry` 모두에서 `ignoreExceptions` 처리해 사용자 실수로 서킷이 열리지 않도록 보호한다.
     - Read Timeout(`ExternalCardTimeoutException`)은 `CircuitBreaker` 실패율에는 즉시 반영하되 `Retry` 대상에서는 제외해 지연 과부하 상태에서의 **Retry Storm(2배 부하 증폭)**을 차단한다.
  3. **표준 오류 코드 분리**: `CallNotPermittedException` → `503 CARD_CIRCUIT_OPEN`, `BulkheadFullException` → `503 CARD_BULKHEAD_FULL`, 외부 5xx/Timeout 최종 실패 → `502 CARD_EXTERNAL_API_ERROR`.

---

## 3. Before vs After 실측 비교

### 3.1 시나리오 S1 — `CARD_A` 연속 503 장애 (`delay=800ms`, 15건 순차)

| 지표 | Before (무방어) | After (Resilience4j) | 개선 효과 |
|---|---:|---:|---|
| **총 소요 시간 (Wall-clock)** | 12,505.1 ms | **5,626.9 ms** | **55.0% 단축** |
| **평균 응답 시간 (Avg)** | 833.61 ms | **375.07 ms** | **55.0% 단축** |
| **중앙값 응답 시간 (P50)** | 832.24 ms | **14.31 ms** | **98.3% 단축 (58.2배)** |
| **최소 Fail-Fast 응답 (Min)** | 822.16 ms | **11.86 ms** | **98.6% 단축 (69.3배)** |
| **응답 상태 분포** | `502 CARD_EXTERNAL_API_ERROR`: 15건 | `502 CARD_EXTERNAL_API_ERROR`: 3건<br>**`503 CARD_CIRCUIT_OPEN`: 12건 (80%)** | 초반 3건 실패 후 즉시 `OPEN`, 이후 12건은 외부 카드사 호출 0회로 장애 전파 차단 |

### 3.2 시나리오 S2 — `CARD_A` 3.5초 지연 장애 (동시 10스레드 × 총 20건)

| 지표 | Before (무방어) | After (Timeout + Bulkhead + CB) | 개선 효과 |
|---|---:|---:|---|
| **총 소요 시간 (Wall-clock)** | 7,550.1 ms | **2,063.9 ms** | **72.7% 단축 (3.7배)** |
| **평균 응답 시간 (Avg)** | 3,716.85 ms | **541.14 ms** | **85.4% 단축 (6.9배)** |
| **중앙값 응답 시간 (P50)** | 3,720.24 ms | **63.29 ms** | **98.3% 단축 (58.8배)** |
| **P95 / Max 응답 시간** | 3,827.39 / 3,848.66 ms | **2,056.63 / 2,058.69 ms** | **Read Timeout(2,000ms) 상한 완벽 준수 (46.3% 단축)** |
| **응답 상태 분포** | `200 OK`: 6건<br>**`500 COMMON_500`: 14건** | `502 CARD_EXTERNAL_API_ERROR`: 5건<br>**`503 CARD_BULKHEAD_FULL`: 15건**<br>**`500 COMMON_500`: 0건** | **미처리 500 오류 14건 → 0건(100% 제거)** |

### 3.3 시나리오 S3 — 장애 격리 검증 (`CARD_A` 서킷 `OPEN` 중 `CARD_B` 동기화 10건)

| 지표 | 결과 (`After`) |
|---|---|
| **성공률** | **10 / 10 (`200 OK`, 100%)** |
| **응답 시간 (Avg / P50 / P95)** | **37.07 ms / 36.55 ms / 41.64 ms** |
| **결론** | `cardA` 서킷 브레이커가 `OPEN`된 상태에서도 독립 인스턴스 `cardB`는 영향 없이 정상 동작 |

---

## 4. 실측 과정에서 포착·해결한 실무 트러블슈팅 2건

1. **Before S2에서 포착된 DB 연쇄 데드락 (`500 COMMON_500` 14건)**:
   - 타임아웃과 Bulkhead가 없는 상태에서 동시 10개 스레드가 3.5초 지연 뒤 한꺼번에 `transactions` `ON DUPLICATE KEY UPDATE` 배치에 진입하면서 `MySQLTransactionRollbackException: Deadlock found when trying to get lock`이 14건 발생했다.
   - `After`에서는 `Bulkhead(maxConcurrentCalls=5)`가 동시 진입을 제한하고 `Read Timeout(2,000ms)`이 3.5초 지연 요청을 선제 차단하여 뒷단 DB 데드락과 `500` 오류가 **0건**으로 완전히 사라졌다.
2. **Spring Framework 6.2 `JdkClientHttpRequest` 동시 타임아웃 시 `CancellationException` 누수 포착 및 수정**:
   - 최초 `After` S2 실측 시 5건의 타임아웃 중 1건이 `RestClientException`이 아닌 `java.util.concurrent.CancellationException` (`JdkClientHttpRequest$TimeoutHandler`의 `CompletableFuture.cancel`)으로 빠져나가 `500 COMMON_500`으로 기록되는 현상을 로그에서 발견했다.
   - `ExternalCardResilienceExecutor.isTimeoutException()`과 `CardAAdapter`/`CardBAdapter`의 `catch` 블록에 `CancellationException`을 추가해 모든 동시 타임아웃이 일관되게 `ExternalCardTimeoutException` → `502 CARD_EXTERNAL_API_ERROR` 및 CircuitBreaker 실패율로 집계되도록 보강했고, 재측정에서 `500` 오류 0건을 검증했다.

---

## 5. 통합 테스트 검증 항목 (`CardResilienceIntegrationTest`)

- **일시적 1회 503 자동 복구**: 1회차 503 → `Retry` 2회차 `200 OK` 성공 및 `cardA` 서킷 `CLOSED` 유지.
- **연속 503 서킷 OPEN & 타 카드사 격리**: `cardA` `OPEN` 후 즉시 `503 CARD_CIRCUIT_OPEN`(외부 호출 0회) + `cardB` `200 OK` 정상 동작.
- **401 인증 오류 서킷 제외**: 잘못된 토큰 6회 반복 시 `400 CARD_INVALID_TOKEN` 반환 및 `cardA` 실패 카운트 0 유지.
- **Read Timeout 미재시도**: `read-timeout-ms=500` 초과 시 외부 호출 정확히 1회만 수행(Retry Storm 차단).

---

## 6. 재현 방법

```bash
# 1. mock-card-server (8081) 및 core-api (8080) 기동
java -jar mock-card-server/build/libs/mock-card-server-0.1.0-SNAPSHOT.jar
set -a && source .env && set +a && java -jar core-api/build/libs/core-api-0.1.0-SNAPSHOT.jar

# 2. 시나리오 S1(연속 503) + S3(CARD_B 격리) 실행
python3 scripts/benchmark/measure_resilience.py "AFTER_RESILIENCE_S1" s1

# 3. 시나리오 S2(3.5초 지연 동시 10스레드 x 20건) 실행 (CLOSED 상태)
python3 scripts/benchmark/measure_resilience.py "AFTER_RESILIENCE_S2" s2
```
