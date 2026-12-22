# FinGuard AI

> **멀티 카드사 거래내역 수집·암호화 보관·대용량 조회/집계·규칙 기반 이상거래 탐지·외부 장애 격리·보안/동시성 하드닝**을 설계·구현하고, **50만 건 DB 튜닝과 Resilience4j 장애 격리를 Before/After 실측 데이터로 검증한 Spring Boot 백엔드 프로젝트**입니다.
>
> *현재 저장소는 금융 데이터 파이프라인·성능·장애 격리·보안 코어 백엔드 구현에 집중했으며, 향후 규칙 기반 탐지 결과를 LLM 소비 리포트로 확장할 수 있는 구조로 설계했습니다.*

[![CI](https://github.com/heechuel/finguard-ai/actions/workflows/ci.yml/badge.svg)](https://github.com/heechuel/finguard-ai/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.4.5-6DB33F?logo=springboot&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8.0-4479A1?logo=mysql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-7-DC382D?logo=redis&logoColor=white)
![Resilience4j](https://img.shields.io/badge/Resilience4j-2.2.0-5C4EE5)
![Testcontainers](https://img.shields.io/badge/Testcontainers-MySQL_8.0_%26_Redis_7-2496ED?logo=docker&logoColor=white)

---

## 1. 핵심 성과 요약

단순 기능 구현에 그치지 않고, **무인덱스(`V1`) / 무방어(`RestClient` 기본값)** 상태의 병목과 장애 전파를 먼저 재현·측정한 뒤 단계적으로 최적화했으며, 이어서 인증·동시성·DoS 취약점까지 Testcontainers 기반 회귀·동시성 테스트로 검증했습니다.

### 1.1 50만 건 거래내역 DB 튜닝 & 캐싱 ([상세 리포트 → `docs/BENCHMARK_DB.md`](docs/BENCHMARK_DB.md))

| 시나리오 (500,000건 중 단일 회원 50,000건 대상) | Before (`V1` / Cache Miss) | After (`V2` / Keyset / Cache Hit) | 개선 효과 |
|---|---:|---:|---|
| **Q1. 최신 거래 1페이지** (`LIMIT 20`) | 302.65 ms | **0.38 ms** | **99.87% 단축 (796배)** — `Filesort` 제거 |
| **Q2. 딥 페이지 조회** (`40,001~40,020행`) | 322.59 ms *(V2 Offset: 98.25 ms)* | **0.31 ms** *(Keyset)* | **99.90% 단축 (1,041배)** — No-Offset Range Scan |
| **Q3. 월별 카테고리 지출 집계 (SQL)** | 290.39 ms | **3.47 ms** | **98.81% 단축 (83.7배)** — Covering Index (힙 접근 0회) |
| **Q4. 기간+카테고리 필터 목록** (`FOOD`, 3개월) | 285.60 ms | **0.31 ms** | **99.89% 단축 (921배)** — 복합 인덱스 조기 종료 |
| **월별 집계 API (HTTP E2E)** | 22.13 ms *(V2 Cache Miss)* | **3.69 ms** *(Redis Cache Hit)* | **83.3% 단축 (6.0배)** — DB 커넥션 점유 0회 |
| **딥 페이지 API (HTTP E2E)** | P50 110.42 / P95 178.71 ms *(Offset)* | **P50 8.16 / P95 12.46 ms** *(Keyset)* | **P50 92.6% / P95 93.0% 단축** — `COUNT(*)` 제거 |

### 1.2 외부 카드사 지연·장애 격리 ([상세 리포트 → `docs/BENCHMARK_RESILIENCE.md`](docs/BENCHMARK_RESILIENCE.md))

| 장애 시나리오 (`mock-card-server` 런타임 장애 주입) | Before (무방어) | After (Timeout + Resilience4j) | 개선 효과 |
|---|---:|---:|---|
| **S1. `CARD_A` 연속 503** (`delay=800ms`, 15건 순차) | Wall 12,505 ms<br>P50 832.24 ms | **Wall 5,627 ms**<br>**P50 14.31 ms** | **P50 98.3% 단축 (58.2배)**<br>초반 3건 실패 후 12건 0호출 Fail-Fast (`503 CARD_CIRCUIT_OPEN`) |
| **S2. `CARD_A` 3.5초 지연** (동시 10스레드 × 20건) | Wall 7,550 ms<br>P50 3,720.24 ms<br>**`500` 오류 14건** | **Wall 2,064 ms**<br>**P50 63.29 ms**<br>**`500` 오류 0건** | **P50 98.3% 단축**, Read Timeout 2s 상한 준수<br>뒷단 DB 데드락 연쇄 오류 **14건 → 0건(100% 제거)** |
| **S3. 타 카드사 격리** (`CARD_A` 서킷 `OPEN` 중 `CARD_B` 10건) | — | **10 / 10 (`200 OK`, 100%)**<br>P50 36.55 ms | 독립 인스턴스(`cardA`/`cardB`)로 장애 전파 완전 차단 |

### 1.3 보안 · 동시성 · 가용성 하드닝 ([상세 문서 → `docs/SECURITY_HARDENING.md`](docs/SECURITY_HARDENING.md))

| 영역 | 주요 보강 내역 | 검증 방식 |
|---|---|---|
| **인증 · 세션** | Spring Boot `3.4.5` CVE 패치 & BCrypt UTF-8 72바이트 검증, Access JWT 즉시 폐기(`jti` + `revokedBeforeMs`, Fail-Closed), Redis Lua CAS 원자적 Refresh Token 회전, 로그인 사전 인증 상태 오라클·타이밍 차이 차단 | `AuthSecurityHardeningIntegrationTest` (5건, 인증 활성화 Redis 7 포함) |
| **카드 동기화 동시성** | Redis 분산 락(`SET NX PX` + Lua 해제)으로 동시 동기화 직렬화(`409`), 타 계정 활성 카드 토큰 교차 등록 차단, `@Version` + `FOR UPDATE` + `lastSyncedAt` 단조 증가로 해지·동기화 TOCTOU 차단, 커서 URI 인젝션·순환·독성 레코드 격리, 사용자별 동시 호출 제한(`429`) | `CardSyncSecurityHardeningIntegrationTest` (6건) |
| **DB · 알림 가용성** | 알림 Outbox `PROCESSING` 리스 만료 자동 회수(`V3`), 거래 조회 `page <= 500`·기간 `<= 366일`·LIKE 이스케이프·5초 타임아웃, 이상거래 분석 청크 스캔·배치 중복 조회·`UNIQUE(transaction_id, alert_type)` 멱등성 | `NotificationAndQueryHardeningIntegrationTest` (3건) |
| **인프라 · 운영 분리** | `docker-compose.yml` MySQL/Redis `127.0.0.1` 루프백 바인딩 및 CLI 비밀번호 인자 제거(`MYSQL_PWD` / `REDISCLI_AUTH`), `application-prod.yml` JDBC `VERIFY_IDENTITY` 및 Redis TLS·인증 강제 | `docker compose config` 및 프로파일 검증 |

---

## 2. 시스템 아키텍처

```mermaid
flowchart LR
    Client["Client / Swagger UI"]

    subgraph CoreAPI["core-api (Spring Boot 3.4.5, :8080)"]
        Security["Spring Security + JJWT<br/>Access JWT 폐기 (Fail-Closed)<br/>AES-256-GCM / HMAC-SHA256"]
        CardSync["CardConnection & CardSync<br/>Redis 분산 락 / @Transactional 분리<br/>JdbcTemplate 500건 배치 업서트"]
        Resilience["ExternalCardResilienceExecutor<br/>cardA / cardB 독립 인스턴스<br/>Per-User Slot -> CB -> Retry -> Bulkhead"]
        TxQuery["TransactionQueryService<br/>QueryDSL (Offset / Keyset)<br/>MonthlySummaryCacheService"]
        Guard["Budget & AlertDetection<br/>규칙 기반 이상거래 3종 탐지<br/>@Async + DB Outbox 리스 회수"]
    end

    subgraph MockCard["mock-card-server (:8081)"]
        MockAPI["Card A / Card B 상이 스펙 API<br/>MockAdminController (시드·장애 주입)<br/>In-Memory ConcurrentHashMap + FaultInjector"]
    end

    MySQL[("MySQL 8.0 (InnoDB, UTC)<br/>Flyway V1 -> V2 -> V3<br/>HikariCP max 10")]
    Redis[("Redis 7 (requirepass)<br/>Refresh Lua CAS / JWT 폐기<br/>분산 락 / 월별 집계 Cache-Aside")]

    Client --> Security
    Security --> CardSync
    Security --> TxQuery
    Security --> Guard

    CardSync --> Resilience
    Resilience -->|"Spring RestClient<br/>(Connect 1s / Read 2s)"| MockAPI
    CardSync --> MySQL
    CardSync -.->|"분산 락 & UNLINK 무효화"| Redis

    TxQuery -->|"Cache Hit 시 DB 0회"| Redis
    TxQuery -->|"Cache Miss / Keyset"| MySQL

    Guard --> MySQL
    Security --> Redis
```

---

## 3. 모듈 구조 및 기술 스택

### 3.1 Gradle 멀티모듈 구조

```text
finguard-ai/
├── core-api/                       # 메인 금융 API 서버 (Port 8080)
│   ├── src/main/java/com/finguard/coreapi/
│   │   ├── domain/
│   │   │   ├── auth/               # 회원가입·로그인·Lua CAS 토큰 회전·즉시 폐기 로그아웃
│   │   │   ├── user/               # 회원 엔티티 및 내 정보 조회
│   │   │   ├── card/               # 카드 연동(AES-256)·증분 동기화·Adapter·Resilience4j
│   │   │   ├── transaction/        # QueryDSL 동적 필터(Offset/Keyset)·월별/기간 집계·Redis 캐시
│   │   │   ├── budget/             # 월별·카테고리별 예산 Upsert 및 지출 진행률
│   │   │   ├── alert/              # 이상거래 3종 탐지·예산 경고
│   │   │   └── notification/       # @Async 비동기 발송·Outbox 지수 백오프·리스 복구 스케줄러
│   │   └── global/                 # Security, JWT, AES/HMAC, RedisDistributedLock, ErrorCode, Async, OpenAPI
│   └── src/main/resources/
│       ├── application.yml         # 로컬/기본 설정 (루트 .env 자동 로드)
│       ├── application-prod.yml    # 운영 프로파일 (MySQL/Redis TLS·인증 강제)
│       └── db/migration/
│           ├── V1__init.sql                                  # 6개 테이블 초기 DDL (무인덱스 기준선)
│           ├── V2__add_transaction_indexes.sql               # 복합·커버링 인덱스 3종
│           └── V3__security_hardening_constraints_and_leases.sql # 리스 만료·유니크 제약·낙관적 락 version
├── mock-card-server/               # 외부 카드사 A/B 시뮬레이터 (Port 8081, DB 의존성 없음)
├── scripts/benchmark/              # 50만 건 시드 SQL, DB/캐시/Resilience4j 실측 자동화 스크립트
├── docs/                           # DB·Resilience4j 벤치마크 리포트 및 보안 하드닝 문서
├── docker-compose.yml              # MySQL 8.0 (UTC) + Redis 7 (requirepass, 127.0.0.1 바인딩)
└── .env.example                    # 환경변수 템플릿
```

### 3.2 기술 스택

| 영역 | 기술 |
|---|---|
| **Language / Framework** | Java 21, Spring Boot 3.4.5, Gradle 8.14 멀티모듈 |
| **Database / Migration** | MySQL 8.0 (InnoDB, `utf8mb4_0900_ai_ci`, UTC), Flyway (`V1`~`V3`) |
| **ORM / Query / Batch** | Spring Data JPA, QueryDSL `5.1.0:jakarta`, `JdbcTemplate` (대량 배치 업서트) |
| **Cache / Auth / Lock** | Redis 7 (Spring Data Redis, Lua CAS, `SET NX PX` 분산 락) |
| **Security / Crypto** | Spring Security (Stateless), JJWT `0.12.6`, AES-256-GCM + HMAC-SHA256 |
| **HTTP / Resilience** | Spring `RestClient` (`JdkClientHttpRequestFactory`), Resilience4j `2.2.0` + Spring AOP |
| **API Docs / Testing** | SpringDoc OpenAPI `2.8.5` (Swagger UI), JUnit 5, Testcontainers (MySQL 8.0 & Redis 7) |

---

## 4. 핵심 설계 의사결정

1. **카드 토큰 보안 저장 (AES-256-GCM + HMAC-SHA256 지문)**
   - 외부 카드 식별 토큰은 매번 랜덤 12바이트 IV를 생성해 AES-256-GCM으로 암호화 저장합니다.
   - 랜덤 IV 특성상 암호문으로는 중복 연동 검사가 불가능하므로, 별도 결정적 지문(`token_fingerprint = HMAC-SHA256`)에 `UNIQUE(user_id, token_fingerprint)`와 `(token_fingerprint, status)` 인덱스를 부여해 복호화 없이 동일 계정·타 계정 활성 토큰 중복 연동을 모두 차단합니다.
   - 평문 토큰은 로그(`log.*`)와 API 응답 어디에도 노출하지 않습니다.
2. **DB 커넥션 풀 보호 (`open-in-view: false` & 외부 API `@Transactional` 분리)**
   - `spring.jpa.open-in-view: false`로 API 응답 직렬화 시점의 DB 커넥션 점유를 차단합니다.
   - 카드 검증·거래내역 증분 동기화에서 외부 카드사 HTTP 호출(`RestClient`)을 `@Transactional` 밖에서 실행하고, 응답 수집 이후 DB 저장 단계만 짧은 트랜잭션으로 분리해 외부 지연이 HikariCP 커넥션 고갈로 번지지 않도록 설계했습니다.
3. **상이한 외부 카드사 스펙 흡수 & 멱등 배치 적재**
   - 요청 경로·헤더·응답 JSON 스키마가 서로 다른 `CARD_A`와 `CARD_B`를 `CardCompanyAdapter` 전략 패턴으로 표준 모델(`ExternalTransaction`)로 정규화했습니다.
   - 마지막 동기화 시각에서 `300초` 겹침 윈도우(`sync-overlap-seconds`)로 재조회해 경계 시각 누락을 방지하고, `JdbcTemplate` 500건 단위 `INSERT ... ON DUPLICATE KEY UPDATE`로 중복 적재와 상태 전이(`APPROVED → CANCELED`)를 멱등 처리합니다.
4. **Resilience4j 명시적 데코레이션 순서 및 예외 정밀 분리**
   - AOP 자기호출(self-invocation) 함정을 피하고 카드사별 독립 인스턴스(`cardA`/`cardB`)를 일관 적용하기 위해 `Per-User Slot → CircuitBreaker → Retry(조회 전용) → Bulkhead` 순으로 명시적 데코레이션을 구성했습니다.
   - `4xx` 클라이언트/토큰 오류(`BusinessException`)는 서킷/재시도에서 제외해 사용자 실수로 서킷이 열리지 않도록 보호하고, Read Timeout(`ExternalCardTimeoutException`)은 서킷 실패율에만 반영하고 Retry는 제외해 **Retry Storm(2배 부하 증폭)**을 차단했습니다.
5. **Redis Cache-Aside 운영 안전장치 (`UNLINK` & Fail-Open)**
   - `TransactionQueryService.getMonthlySummary()`에서 메서드 레벨 `@Transactional`을 제거해 **Cache Hit 시 DB 커넥션을 0회 점유**합니다.
   - 대량 키 스캔 시 Redis 단일 스레드를 멈추는 `KEYS *` 대신 사용자별 키 Set(`finguard:summary:monthly:keys:{userId}`)을 관리하고, 거래 동기화 완료 시 사용자 prefix를 검증한 뒤 비블로킹 `UNLINK`로 무효화합니다. Redis 장애 시에는 예외를 전파하지 않고 DB 조회로 자동 폴백(Fail-Open)합니다.
6. **경량 비동기 알림 아키텍처 (`@Async` + DB Outbox 리스 회수)**
   - 프로젝트 규모 대비 과도한 인프라(Kafka/RabbitMQ)를 배제하고, `AlertDetectionService`가 고액(100만 원 이상)·단시간 반복(5분 내 3건 이상)·심야(KST 00~05시 5만 원 이상) 이상거래 및 예산 경고/초과를 탐지한 뒤 `@Async` 비동기 발송과 `notification_retries` 테이블 기반 지수 백오프·`PROCESSING` 리스 만료 자동 회수 스케줄러로 안정성을 확보했습니다.
7. **인증·동시성 보안 하드닝 (Fail-Closed 폐기 & 분산/낙관적 락)**
   - 인증 경계(`AccessTokenRevocationStore`)는 캐시와 달리 Fail-Closed 정책을 적용해 로그아웃·비활성화 직후 Access JWT를 즉시 차단하고, Refresh Token 회전은 Redis Lua CAS로 동시 재발급 경합을 원자적으로 방어합니다.
   - 카드 동기화와 해지 간 TOCTOU 경합은 `RedisDistributedLock`, `@Version` 낙관적 잠금, `FOR UPDATE` 비관적 잠금의 조합으로 차단했습니다.
8. **정밀한 금융 데이터 타입 기준**
   - 금액은 부동소수점 오차를 없애기 위해 `BIGINT`(`long`/`Long`), 시각은 타임존 혼선을 막기 위해 UTC `DATETIME(6)`(`Instant`), 상태·카테고리는 스키마 변경 유연성을 위해 `VARCHAR` + Java `Enum`을 일관 적용했습니다.

---

## 5. 실측 과정에서 해결한 주요 트러블슈팅

### Case 1. 외부 지연 동시 요청 시 MySQL `ON DUPLICATE KEY UPDATE` 연쇄 데드락 (`500` 14건 → 0건)
- **현상**: 무방어(`Before`) S2 시나리오(3.5초 지연, 동시 10스레드 × 20건)에서 6건만 성공하고 14건이 `500 COMMON_500`으로 실패했습니다.
- **원인**: 타임아웃과 동시성 제한이 없어 10개 스레드가 3.5초 대기 후 동일한 카드 거래 묶음을 동시에 `INSERT ... ON DUPLICATE KEY UPDATE`로 밀어 넣으면서 InnoDB Gap/Insert Intention Lock 경합으로 `MySQLTransactionRollbackException: Deadlock found when trying to get lock`이 연쇄 발생했습니다.
- **해결**: `Bulkhead(maxConcurrentCalls=5, maxWait=0ms)`로 카드사별 동시 진입을 제한하고 `Read Timeout(2,000ms)`으로 지연 요청을 선제 차단한 결과, 뒷단 DB 데드락과 미처리 `500` 오류가 **14건 → 0건**으로 완전히 해소되었습니다. 이후 카드 단위 Redis 분산 락까지 추가해 동일 카드 동시 동기화 자체를 직렬화(`409`)했습니다.

### Case 2. Spring Framework 6.2 `JdkClientHttpRequest` 동시 타임아웃 `CancellationException` 누수
- **현상**: Resilience4j 적용 후 최초 S2 동시 부하 측정 시, 5건의 타임아웃 중 1건이 `502`가 아닌 `500 COMMON_500`으로 빠져나가는 현상을 포착했습니다.
- **원인**: Spring Framework 6.2의 `JdkClientHttpRequest$TimeoutHandler`가 `CompletableFuture.cancel()`을 호출할 때 경쟁 조건에 따라 `RestClientException`이 아닌 `java.util.concurrent.CancellationException`을 직접 던지는 동작을 확인했습니다.
- **해결**: `ExternalCardResilienceExecutor.isTimeoutException()`과 `CardAAdapter`/`CardBAdapter`에 `CancellationException` 매핑을 보강해 모든 동시 타임아웃이 일관되게 `ExternalCardTimeoutException` → `502 CARD_EXTERNAL_API_ERROR` 및 CircuitBreaker 실패율로 집계되도록 수정하고 재측정으로 `500` 0건을 검증했습니다.

---

## 6. 도메인 모델 (6개 테이블, Flyway `V1`~`V3`)

| 테이블 | 역할 | 주요 제약 및 인덱스 |
|---|---|---|
| `users` | 회원 계정 (`role`, `status`) | `uk_users_email(email)` |
| `card_connections` | 외부 카드 연동 정보 (`encrypted_card_token`, `token_fingerprint`, `last_synced_at`, `version`) | `uk_card_connections_user_fingerprint(user_id, token_fingerprint)`<br>**`V3`** `idx_card_connections_fingerprint_status(token_fingerprint, status)` |
| `transactions` | 카드 승인/취소 거래내역 (`amount BIGINT`, `transacted_at DATETIME(6)`) | `uk_transactions_card_external(card_connection_id, external_tx_id)`<br>**`V2`** 복합·커버링 인덱스 3종 |
| `budgets` | 월별·카테고리별(또는 전체) 예산 한도 및 경고 임계치 | `uk_budgets_user_month_category(user_id, budget_month, category)` |
| `alerts` | 이상거래 탐지 및 예산 경고 알림 (`UNREAD`/`READ`/`DISMISSED`) | `idx_alerts_user_status_created(user_id, status, created_at)`<br>**`V3`** `uk_alerts_transaction_type(transaction_id, alert_type)` |
| `notification_retries` | 비동기 알림 발송 재시도 큐 (`PENDING`/`PROCESSING`/`SENT`/`FAILED`/`DEAD_LETTER`, `processing_expires_at`) | `uk_notification_retries_alert_channel(alert_id, channel)`<br>`idx_notification_retries_status_next_retry(status, next_retry_at)`<br>**`V3`** `idx_notification_retries_status_lease(status, processing_expires_at)` |

---

## 7. 주요 REST API 엔드포인트

### `core-api` (`http://localhost:8080`)

| 도메인 | Method | Path | 설명 |
|---|---|---|---|
| **Auth / User** | `POST` | `/api/v1/auth/signup` | 회원가입 (UTF-8 72바이트 비밀번호 검증 포함) |
| | `POST` | `/api/v1/auth/login` | 로그인 (Access/Refresh JWT 발급, 상태 오라클 차단) |
| | `POST` | `/api/v1/auth/refresh` | 토큰 재발급 (Redis Lua CAS 원자적 Rotation) |
| | `POST` | `/api/v1/auth/logout` | 로그아웃 (Refresh Token 삭제 + Access JWT 즉시 폐기 + 캐시 무효화) |
| | `GET` | `/api/v1/users/me` | 내 회원 정보 조회 |
| **Cards** | `POST` | `/api/v1/cards/connections` | 외부 카드 토큰 검증 및 AES-256 암호화 연동 |
| | `GET` | `/api/v1/cards/connections` | 내 연동 카드 목록 조회 (토큰 미노출) |
| | `DELETE` | `/api/v1/cards/connections/{connectionId}` | 카드 연동 해지 (`DISCONNECTED`) |
| | `POST` | `/api/v1/cards/connections/{connectionId}/sync` | 거래내역 증분 동기화 + 분산 락 직렬화 + 캐시 무효화 |
| **Transactions** | `GET` | `/api/v1/transactions` | 동적 필터 거래내역 조회 (Offset 페이징, `page <= 500` 상한) |
| | `GET` | `/api/v1/transactions/cursor` | 동적 필터 거래내역 조회 (**Keyset No-Offset 커서 페이징**) |
| | `GET` | `/api/v1/transactions/summary/monthly` | 월별·카테고리별 지출 집계 (**Redis Cache-Aside**) |
| | `GET` | `/api/v1/transactions/summary/categories` | 임의 기간 카테고리별 지출 집계 |
| **Budgets** | `PUT` | `/api/v1/budgets` | 월별·카테고리별 예산 등록/수정 (Upsert) |
| | `GET` | `/api/v1/budgets?month=YYYY-MM` | 월별 예산 및 실지출 대비 진행률 조회 |
| | `DELETE` | `/api/v1/budgets/{budgetId}` | 예산 삭제 |
| **Alerts** | `POST` | `/api/v1/alerts/analyze` | 이상거래(고액·반복·심야) 및 예산 경고 분석 실행 |
| | `GET` | `/api/v1/alerts` | 내 알림 목록 조회 (상태별 필터) |
| | `PATCH` | `/api/v1/alerts/{alertId}/read` | 알림 읽음 처리 (`READ`) |
| | `PATCH` | `/api/v1/alerts/{alertId}/dismiss` | 알림 무시 처리 (`DISMISSED`) |

### `mock-card-server` (`http://localhost:8081`)

| 구분 | Method | Path | 설명 |
|---|---|---|---|
| **Card A** | `POST` / `GET` | `/mock/card-a/cards/verify`, `/mock/card-a/transactions` | 카드사 A 토큰 검증 및 거래내역 조회 |
| **Card B** | `POST` / `GET` | `/mock/card-b/auth/check`, `/mock/card-b/approvals` | 카드사 B 상이 스펙 검증 및 승인내역 조회 |
| **Mock Admin** | `POST` | `/mock/admin/cards`, `/mock/admin/transactions` | 테스트용 동적 카드/시드 거래 생성 및 추가 |
| | `GET` / `PUT` / `DELETE` | `/mock/admin/faults`, `/mock/admin/faults/{cardCompany}` | 카드사별 지연(ms)·오류율·강제 HTTP 상태코드 주입/초기화 |

---

## 8. 로컬 실행 및 검증 가이드

### 8.1 사전 요구사항
- Java 21, Docker & Docker Compose

### 8.2 환경변수 설정 및 인프라 기동

```bash
# 1. 환경변수 파일 생성
cp .env.example .env

# 2. 32바이트 Base64 보안 키 생성 후 .env의 JWT_SECRET_KEY, AES_MASTER_KEY, DB 비밀번호, REDIS_PASSWORD 입력
openssl rand -base64 32
openssl rand -base64 32

# 3. MySQL 8.0 + Redis 7 컨테이너 기동 (127.0.0.1 루프백 바인딩)
docker compose up -d
```

> 로컬에 `3306` 포트가 이미 사용 중이라면 `.env`의 `DB_PORT`를 다른 포트(예: `3308`)로 변경하면 `docker-compose.yml`과 `core-api/src/main/resources/application.yml`에 동일하게 자동 반영됩니다.

### 8.3 애플리케이션 실행 및 Swagger UI 확인

```bash
# 터미널 1: 외부 Mock 카드사 서버 기동 (Port 8081)
./gradlew :mock-card-server:bootRun

# 터미널 2: FinGuard Core API 서버 기동 (Port 8080, 루트 .env 자동 로드)
./gradlew :core-api:bootRun
```

- **Core API Swagger UI**: `http://localhost:8080/swagger-ui.html`
- **Mock Card Server Swagger UI**: `http://localhost:8081/swagger-ui.html`

### 8.4 테스트 실행 (Testcontainers MySQL 8.0 & Redis 7)

H2 인메모리 DB를 사용하지 않고, 실제 MySQL 8.0 및 인증(`--requirepass`) 활성화 Redis 7 컨테이너(Testcontainers)와 Flyway(`V1`~`V3`) 마이그레이션으로 전체 **36건(`core-api` 32건 + `mock-card-server` 4건)**의 단위·통합·동시성 테스트를 검증합니다.

```bash
./gradlew test
```

### 8.5 성능·장애 벤치마크 재현

- **50만 건 DB 튜닝 & 캐시 벤치마크**: [`docs/BENCHMARK_DB.md`](docs/BENCHMARK_DB.md) 참고 (`scripts/benchmark/seed_500k.sql`, `measure_db.py`, `measure_cache.py`)
- **외부 카드사 지연·장애 격리 벤치마크**: [`docs/BENCHMARK_RESILIENCE.md`](docs/BENCHMARK_RESILIENCE.md) 참고 (`scripts/benchmark/measure_resilience.py`)

---

## 9. 관련 문서

- [`docs/BENCHMARK_DB.md`](docs/BENCHMARK_DB.md) — 50만 건 DB 인덱스·Keyset 페이징·Redis 캐시 Before/After 벤치마크 리포트
- [`docs/BENCHMARK_RESILIENCE.md`](docs/BENCHMARK_RESILIENCE.md) — 외부 카드사 지연·장애 격리(Resilience4j) Before/After 벤치마크 리포트
- [`docs/SECURITY_HARDENING.md`](docs/SECURITY_HARDENING.md) — 인증·세션·동시성·가용성 보안 하드닝 설계 및 테스트 검증 정리
