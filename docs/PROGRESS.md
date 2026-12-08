# FinGuard AI — 프로젝트 진행 현황 (Memory & Handoff)

> 새 대화를 시작할 때 이 문서를 먼저 확인해 현재 진행 상태와 로컬 환경 결정을 이어갑니다.  
> 마지막 업데이트: 2026-12-08 18:50 (QueryDSL 거래 조회·지출 집계 + 예산 관리 + 이상거래 탐지 + @Async DB 재시도 알림 구현·테스트·커밋 완료)

---

## 1. 완료된 작업 (Day 1 ~ Day 2)
1. **엔지니어링 규칙 수립**: [AGENTS.md](../AGENTS.md) 작성 (기술 스택, Scope Cut, 성능·보안 가드레일)
2. **Gradle 멀티모듈 구축**
   - Gradle Wrapper `8.14` / Java `21` / Spring Boot `3.4.3`
   - `group = 'com.finguard'`, `version = '0.1.0-SNAPSHOT'`
   - `core-api` (Port `8080`, `finguard-core-api`): Web(`RestClient`), Validation, JPA, Redis, Security, Actuator, MySQL Connector, Flyway(`core`/`mysql`), JJWT `0.12.6`, SpringDoc `2.8.5`, Testcontainers(`junit-jupiter`, `mysql`)
   - `mock-card-server` (Port `8081`, `finguard-mock-card-server`): Web, Validation, SpringDoc `2.8.5` (**JPA/DB 의존성 없음 — 인메모리 `ConcurrentHashMap` 전용**)
   - `./gradlew clean build` 통과 확인
3. **보안·환경변수 및 인프라 구성**
   - `.gitignore`: `.env`, `.env.local`, `.idea/`, `*.iml`, `build/`, `.gradle/` 차단 확인
   - `.env`: 로컬 전용(Git 추적 제외), `.env.example`: `CHANGE_ME_...` 플레이스홀더 기반 커밋용 템플릿
   - `docker-compose.yml`: MySQL 8.0 (`utf8mb4_0900_ai_ci`, UTC `+00:00`) + Redis 7 (`--appendonly no`)
   - `core-api/src/main/resources/application.yml`:
     - `spring.config.import`로 루트 `.env` 자동 로드
     - JDBC `serverTimezone=UTC&rewriteBatchedStatements=true`, HikariCP `maximum-pool-size: 10`, `connection-timeout: 3000`
     - JPA `open-in-view: false`, `ddl-auto: validate`, `format_sql: true`, `jdbc.time_zone: UTC`
     - Flyway `enabled: true`, `baseline-on-migrate: true`, `locations: classpath:db/migration`
     - `finguard.security.*` (Access 30분 / Refresh 7일 / 32바이트 Base64 JWT·AES 키), `finguard.external.*` (`mock-card-base-url`, `sync-page-size: 100`, `sync-overlap-seconds: 300`)
4. **Git & GitHub 초기 푸시 완료**
   - 원격 저장소: `https://github.com/heechuel/finguard-ai` (**Private**)
   - 브랜치: `main` → `origin/main` 추적 설정
   - 원격 기준 커밋: `fbfeec7` (`chore: FinGuard AI 멀티모듈 초기 구조 및 인프라 설정`)
   - 커밋 제외 유지: `.env`, `.idea/`, `*.iml`, `.gradle/`, `build/`, `skills/`
5. **1주차 6개 테이블 초기 스키마 DDL 작성 및 Flyway 적용 검증 (`V1__init.sql`, 커밋 `41bba1e`)**
   - 파일: `core-api/src/main/resources/db/migration/V1__init.sql`
   - 6개 테이블: `users`, `card_connections`, `transactions`, `budgets`, `alerts`, `notification_retries`
   - 핵심 설계 포인트:
     - 금액 `BIGINT`(원 단위 정수), 시각 `DATETIME(6)`(UTC), 상태/카테고리 `VARCHAR` + Java `Enum` 기준, Hibernate 6 `ddl-auto: validate` 호환(`CHAR`·`TINYINT(1)` 회피)
     - `card_connections`: AES-256 암호화 토큰(`encrypted_card_token`) + 중복 연동 방지용 지문(`token_fingerprint`, `UNIQUE (user_id, token_fingerprint)`)
     - `transactions`: 배치 수집 멱등성용 `UNIQUE (card_connection_id, external_tx_id)`만 구성, **조회/집계용 복합·커버링 인덱스 미생성(3주차 Before 측정 보호)**
     - `notification_retries`: Kafka/RabbitMQ 없이 `@Async` + DB 재시도 스케줄러용 `(status, next_retry_at)` 인덱스 및 `(alert_id, channel)` 중복 발송 방지 유니크 제약
   - 로컬 MySQL(`finguard-mysql`, 포트 `3308`)에서 Flyway `V1` 마이그레이션 성공(`checksum: 434929319`) 및 6개 테이블 생성 검증 완료
6. **6개 테이블 JPA 엔티티 매핑 및 Testcontainers(MySQL 8.0) 정합성 검증 완료 (커밋 `22d20e5`)**
   - 공통 기반: `JpaAuditingConfig`, `BaseTimeEntity` (UTC `Instant`)
   - 6개 도메인 엔티티 + 12개 Enum 구현 및 `EntitySchemaValidationTest` 통과
7. **공통 응답/예외 처리 + Spring Security/JJWT/AES-256 인증·암호화 기반 구현 완료 (커밋 `399dd15`)**
   - 공통 응답/예외: `ApiResponse<T>`, `ErrorCode`, `ErrorResponse` (`fieldErrors` 포함), `BusinessException`, `GlobalExceptionHandler`
   - 암호화: `AesCryptoService` — AES-256-GCM(12바이트 랜덤 IV + 128비트 인증 태그) + 서버 마스터 키 기반 `HmacSHA256` 64자 Hex 지문(`fingerprint`)
   - 인증/보안: `SecurityProperties`, `JwtTokenProvider`(JJWT `0.12.6`, Access/Refresh `type` 클레임 혼용 차단), `JwtAuthenticationFilter`, `CustomAuthenticationEntryPoint`(401 JSON), `CustomAccessDeniedHandler`(403 JSON), `SecurityConfig`(Stateless, BCrypt), `SwaggerConfig`(BearerAuth)
   - 인증/회원 API: `POST /api/v1/auth/signup`, `POST /api/v1/auth/login`, `POST /api/v1/auth/refresh` (Redis `RefreshTokenStore` HMAC 지문 저장 + Refresh Token Rotation), `POST /api/v1/auth/logout`, `GET /api/v1/users/me`
   - 테스트 검증: `AesCryptoServiceTest`, `JwtTokenProviderTest`, `AuthIntegrationTest` 통과
8. **`mock-card-server` 인메모리(`ConcurrentHashMap`) Mock 카드사 A/B 및 관리자 제어 API 완료 (커밋 `b523682`)**
   - 도메인·저장소·장애 시뮬레이션: `MockCardCompany`, `MockCardAccount`, `MockTransactionRecord`, `FaultInjectionPolicy`, `InMemoryCardStore` (기본 시드 `card-a-token-001` 12건·`card-b-token-001` 8건), `FaultInjector`
   - 카드사 A (`CardAController`): `POST /mock/card-a/cards/verify`, `GET /mock/card-a/transactions` (커서 페이징)
   - 카드사 B (`CardBController`): `POST /mock/card-b/auth/check`, `GET /mock/card-b/approvals` (오프셋 `page`/`limit` 페이징)
   - 관리자 제어 (`MockAdminController`): `POST /mock/admin/cards`, `POST /mock/admin/transactions`, `PUT/GET/DELETE /mock/admin/faults`
   - 테스트 검증: `MockCardServerTest` (MockMvc 4개 통합 시나리오) 통과
9. **`core-api` 외부 카드 연동 및 거래내역 증분 동기화 구현 완료 (커밋 `e77dd91`)**
   - 외부 연동 계층 (`RestClient` + Adapter 패턴, 1주차 Resilience4j 미적용): `ExternalCardProperties`, `ExternalCardClientConfig`, `CardCompanyAdapter`, `CardAAdapter`(커서 페이징), `CardBAdapter`(오프셋 페이징 + 이질적 필드 정규화), `CardCompanyAdapterRegistry`
   - 배치 적재 계층: `TransactionBatchRepository` (`JdbcTemplate.batchUpdate` 500건 청크 + `ON DUPLICATE KEY UPDATE` 멱등 업서트 + UTC `LocalDateTime` 바인딩), `TransactionRepository`
   - 트랜잭션 경계 분리: `CardConnectionService` / `CardSyncService`(외부 `RestClient` 호출 오케스트레이션 — `@Transactional` 미선언) ↔ `CardConnectionPersistenceService`(짧은 DB 읽기/쓰기 트랜잭션 전용)
   - API (`CardConnectionController`): `POST /api/v1/cards/connections`, `GET /api/v1/cards/connections`, `DELETE /api/v1/cards/connections/{connectionId}` (soft-disconnect & 재연동 `reconnect` 지원), `POST /api/v1/cards/connections/{connectionId}/sync` (5분 안전 겹침 버퍼 증분 수집, 장애 시 `SYNC_FAILED` 전이)
   - 테스트 검증: `CardIntegrationTest` (Testcontainers MySQL 8.0 + Redis 7 + 로컬 Mock HTTP 서버) 포함 `./gradlew test` 전체 통과
10. **QueryDSL 거래내역 동적 필터 조회 및 월별·기간별 지출 집계 API 구현 완료 (커밋 `d8a829a`)**
    - QueryDSL 5.1.0(Jakarta) 세팅 및 `QuerydslConfig`(`JPAQueryFactory`) 구성
    - 커스텀 리포지토리: `TransactionQueryRepository` / `TransactionQueryRepositoryImpl` — `card_connections` 단일 JOIN DTO 프로젝션(N+1 차단), `transacted_at` 컬럼 가공 없이 UTC 반열린 구간(`[from, to)`) Range Scan 친화적 쿼리, 단일 `GROUP BY category`/`status` 집계
    - API (`TransactionController`): `GET /api/v1/transactions` (동적 필터 + Offset 페이징, 3주차 Before 실험 기준선), `GET /api/v1/transactions/summary/monthly?month=YYYY-MM`, `GET /api/v1/transactions/summary/categories?from=...&to=...`
    - 테스트 검증: `TransactionQueryIntegrationTest` 통과
11. **예산(`budgets`) 관리 + 규칙 기반 이상거래 탐지(`alerts`) + `@Async` DB 재시도(`notification_retries`) 완료 (커밋 `babb0ca`)**
    - 예산 API (`BudgetController`, `BudgetService`): `PUT /api/v1/budgets`(Upsert), `GET /api/v1/budgets?month=YYYY-MM`(단일 `GROUP BY`로 `TOTAL` 및 전 카테고리 사용률·`NORMAL`/`WARNING`/`EXCEEDED` 계산), `DELETE /api/v1/budgets/{budgetId}`
    - 이상거래 탐지 & 예산 알림 (`AlertDetectionService`, `AlertController`):
      - 3종 이상거래 탐지: 단건 고액(`ANOMALY_HIGH_AMOUNT`), 심야 KST 00~05시(`ANOMALY_NIGHT_SPEND`), 동일 가맹점 5분 내 3회 이상 슬라이딩 윈도우 O(N) 반복 결제(`ANOMALY_RAPID_REPEAT`) + 월별 예산 `BUDGET_WARNING`/`BUDGET_EXCEEDED` (모두 중복 생성 차단 멱등성 보장)
      - `CardSyncService` 동기화 완료 후 자동 분석 트리거(장애 격리) + `POST /api/v1/alerts/analyze` 수동 분석 + `GET /api/v1/alerts`, `PATCH /api/v1/alerts/{id}/read`, `PATCH /api/v1/alerts/{id}/dismiss`
    - `@Async` + DB 재시도 스케줄러 (`AsyncConfig`, `NotificationDispatchService`, `NotificationRetryPersistenceService`, `NotificationRetryScheduler`):
      - `Alert`와 동일 트랜잭션에 `NotificationRetry` 저장(경량 Outbox) → `@TransactionalEventListener(AFTER_COMMIT)` + `@Async("notificationTaskExecutor")` 비동기 발송
      - 원자적 `PENDING → PROCESSING` 선점(`claimForProcessing`), 외부 발송 구간 트랜잭션 분리, 실패 시 지수 백오프(`30s → 60s → 120s`) 예약 및 3회 초과 시 `DEAD_LETTER` 전이
    - 테스트 검증: `BudgetAndAlertIntegrationTest` + `EntitySchemaValidationTest`(`QuerydslConfig` import 보강) 포함 `./gradlew test` 12/12 전체 통과

---

## 2. Git 커밋 및 푸시 현황
- 원격 저장소(`origin/main`) 최신 반영 완료:
  - `fbfeec7` ~ `b413cdc` (1주차 인프라·스키마·엔티티·인증·Mock 카드사·카드 연동/증분 동기화)
  - `d8a829a` — `feat(transaction): QueryDSL 거래내역 동적 필터 조회 및 월별·카테고리별 지출 집계 API 구현`
  - `babb0ca` — `feat(guard): 예산 관리, 규칙 기반 이상거래 탐지 및 @Async DB 재시도 알림 구현`
  - 최신 `docs: 진행 현황(PROGRESS.md) 최신화` 포함 전체 푸시 완료

---

## 3. 로컬 환경 특이사항 (반드시 기억)
- **로컬 MySQL 포트**: `3308` 사용 중 (로컬 `.env`에 `DB_PORT=3308` 설정)
  - `3306`: 호스트 점유 중
  - `3307`: 다른 프로젝트 컨테이너(`changdae-site-mysql-1`) 사용 중
  - `3308`: `finguard-mysql` 할당 (`0.0.0.0:3308 -> 3306/tcp`, healthy 확인)
- **로컬 Redis 포트**: `6379` (`finguard-redis`, `0.0.0.0:6379 -> 6379/tcp`, healthy 확인)
- **로컬 Docker Engine 29.x + Testcontainers 호환**:
  - 로컬 Docker Engine `29.10.1` (`MinAPI=1.40`) 환경에서 Testcontainers `1.20.5`(`docker-java` 기본 API `1.32`) 400 오류 방지를 위해 `core-api/src/test/resources/docker-java.properties`에 `api.version=1.44` 설정 완료
- `.env.example`은 공유 템플릿이므로 기본값 `DB_PORT=3306` 유지

---

## 4. 다음 작업 예정 (Next Steps — 3주차 성능·장애 Before/After 실험)
1. 원격 저장소(`origin/main`) 푸시 및 로컬 `core-api`(8080) + `mock-card-server`(8081) Swagger UI End-to-End 시나리오 검증
2. **DB 조회/집계 성능 Before/After 실험**:
   - 대용량 거래내역 시드(50만~100만 건) 적재 → `V1` 무인덱스 상태 `EXPLAIN ANALYZE` + 부하 측정(Before)
   - `V2` 복합·커버링 인덱스 마이그레이션 + Keyset(No-Offset) 커서 페이징/집계 Redis 캐싱(선택) 적용 후 After 측정 비교 문서화
3. **외부 카드사 지연·장애 격리 Before/After 실험**:
   - `mock-card-server` `/mock/admin/faults`로 지연/503 주입 → Resilience4j 미적용 상태 스레드·응답 지연 측정(Before)
   - `RestClient` 타임아웃 + Resilience4j(CircuitBreaker / Retry / Bulkhead) 적용 후 장애 격리 After 측정 비교 문서화
