# FinGuard AI — 프로젝트 진행 현황 (Memory & Handoff)

> 새 대화를 시작할 때 이 문서를 먼저 확인해 현재 진행 상태와 로컬 환경 결정을 이어갑니다.  
> 마지막 업데이트: 2026-12-09 00:57 (1순위 보안 패치 7건 구현 및 Testcontainers 27/27 테스트 통과)

---

## 1. 완료된 작업 (1주차 ~ 3주차 + 마무리)
1. **엔지니어링 규칙 수립**: [AGENTS.md](../AGENTS.md) 작성 (기술 스택, Scope Cut, 성능·보안 가드레일)
2. **Gradle 멀티모듈 구축**
   - Gradle Wrapper `8.14` / Java `21` / Spring Boot `3.4.3`
   - `group = 'com.finguard'`, `version = '0.1.0-SNAPSHOT'`
   - `core-api` (Port `8080`, `finguard-core-api`): Web(`RestClient`), Validation, JPA, Redis, Security, Actuator, MySQL Connector, Flyway(`core`/`mysql`), QueryDSL `5.1.0:jakarta`, JJWT `0.12.6`, Resilience4j `2.2.0` + AOP, SpringDoc `2.8.5`, Testcontainers(`junit-jupiter`, `mysql`)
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
     - `finguard.security.*`, `finguard.external.*` (Connect `1000ms` / Read `2000ms`), `finguard.detection.*`, `finguard.notification.*`, `finguard.cache.*`, `resilience4j.*` (`cardA`, `cardB`)
4. **Git & GitHub 초기 푸시 완료**
   - 원격 저장소: `https://github.com/heechuel/finguard-ai` (**Private**)
   - 브랜치: `main` → `origin/main` 추적 설정
   - 커밋 제외 유지: `.env`, `.idea/`, `*.iml`, `.gradle/`, `build/`, `skills/`
5. **1주차 6개 테이블 초기 스키마 DDL 작성 및 Flyway 적용 검증 (`V1__init.sql`, 커밋 `41bba1e`)**
   - 6개 테이블: `users`, `card_connections`, `transactions`, `budgets`, `alerts`, `notification_retries`
   - 금액 `BIGINT`, 시각 `DATETIME(6)`(UTC), 상태/카테고리 `VARCHAR` + Java `Enum`, `V1` 무인덱스 가드레일 준수
6. **6개 테이블 JPA 엔티티 매핑 및 Testcontainers(MySQL 8.0) 정합성 검증 완료 (커밋 `22d20e5`)**
7. **공통 응답/예외 처리 + Spring Security/JJWT/AES-256 인증·암호화 기반 구현 완료 (커밋 `399dd15`)**
8. **`mock-card-server` 인메모리(`ConcurrentHashMap`) Mock 카드사 A/B 및 관리자 제어 API 완료 (커밋 `b523682`)**
9. **`core-api` 외부 카드 연동 및 거래내역 증분 동기화 구현 완료 (커밋 `e77dd91`)**
10. **QueryDSL 거래내역 동적 필터 조회 및 월별·기간별 지출 집계 API 구현 완료 (커밋 `d8a829a`)**
11. **예산(`budgets`) 관리 + 규칙 기반 이상거래 탐지(`alerts`) + `@Async` DB 재시도(`notification_retries`) 완료 (커밋 `babb0ca`)**
12. **3주차 실험 1 — 50만 건 DB 조회·집계 성능 튜닝 Before/After 완료 (커밋 `7bc8e28`)**
    - 벤치마크 데이터셋 & 스크립트: `scripts/benchmark/seed_500k.sql` (500,000건, 회원 10명 × 50,000건), `measure_db.py`, `measure_cache.py`
    - Flyway `V2__add_transaction_indexes.sql`: 복합·커버링 인덱스 3종(`idx_transactions_user_transacted_id`, `idx_transactions_user_status_transacted_cat_amt`, `idx_transactions_user_category_transacted_id`)
    - Keyset(No-Offset) 커서 페이징: `GET /api/v1/transactions/cursor` (`TransactionCursorPageResponse`, `size+1` 조회로 `COUNT(*)` 제거, 복합 커서 `(transacted_at, id)` Range Scan 최적화)
    - 월별 집계 Redis Cache-Aside: `MonthlySummaryCacheService` (Fail-Open, 사용자별 키 Set + `UNLINK` 비블로킹 무효화, `CardSyncService` 동기화 시 자동 무효화, Cache Hit 시 DB 커넥션 점유 0회)
    - 핵심 실측 결과 (`docs/BENCHMARK_DB.md`):
      - Q1 최신 1페이지: `302.65ms → 0.38ms` (**99.87% 단축, 796배**)
      - Q2 딥 페이지(40,000행): V1 Offset `322.59ms` / V2 Offset `98.25ms` → **V2 Keyset `0.31ms`** (**99.90% 단축, 1,041배**)
      - Q3 월별 카테고리 집계: `290.39ms → 3.47ms` (**Covering Index Range Scan, 98.81% 단축, 83.7배**)
      - Q4 기간+카테고리 필터: `285.60ms → 0.31ms` (**99.89% 단축, 921배**)
      - HTTP E2E 월별 집계 API: Cache Miss `22.13ms` → **Redis Cache Hit `3.69ms`** (**83.3% 단축, 6.0배**)
13. **3주차 실험 2 — 외부 카드사 지연·장애 격리 Resilience4j Before/After 완료 (커밋 `3e2ca95`)**
    - `RestClient` 타임아웃: `ExternalCardClientConfig` (`JdkClientHttpRequestFactory`, Connect `1,000ms` / Read `2,000ms`)
    - 카드사별 독립 격리: `ExternalCardResilienceExecutor` (`cardA`/`cardB` 인스턴스 분리, `CircuitBreaker → Retry(조회 전용) → Bulkhead` 조합)
    - 예외 분리: `ExternalCardTransientException` / `ExternalCardTimeoutException` (401/403 오입력은 서킷·재시도 제외, Read Timeout은 서킷 반영 + Retry 제외로 Retry Storm 차단, Spring 6.2 `JdkClientHttpRequest` `CancellationException` 타임아웃 처리 보강)
    - 표준 에러 코드 추가: `503 CARD_CIRCUIT_OPEN`, `503 CARD_BULKHEAD_FULL`
    - 통합 테스트 & 벤치마크 (`CardResilienceIntegrationTest`, `scripts/benchmark/measure_resilience.py`, `docs/BENCHMARK_RESILIENCE.md`):
      - S1 연속 503(15건): Wall-clock `12,505ms → 5,627ms`, P50 `832.24ms → 14.31ms` (**98.3% 단축**, 12건 0호출 Fail-Fast)
      - S2 3.5초 지연(동시 10스레드 × 20건): Wall-clock `7,550ms → 2,064ms`, Avg `3,716.85ms → 541.14ms`, P50 `3,720.24ms → 63.29ms` (**98.3% 단축**), 미처리 `500` 오류(DB 데드락) **14건 → 0건**
      - S3 장애 격리: `CARD_A` 서킷 `OPEN` 중 `CARD_B` **10/10 200 OK (100% 성공, P50 36.55ms)**
    - 전체 `./gradlew test` (`core-api` 18/18 + `mock-card-server` 4/4) 통과 검증 완료
14. **포트폴리오 최종 패키징 완료 (`README.md`)**
    - 루트 [`README.md`](../README.md) 작성: 핵심 성과 요약(50만 건 DB 튜닝 + Resilience4j 장애 격리), 시스템 아키텍처(Mermaid), 모듈 구조·기술 스택, 7대 핵심 설계 의사결정, 실측 트러블슈팅 2건(MySQL 데드락, Spring 6.2 `CancellationException` 누수), 도메인 모델 및 REST API 일람, 로컬 실행·Swagger·Testcontainers 테스트·벤치마크 재현 가이드 수록
    - 미사용 보일러플레이트 파일 `HELP.md` 로컬 정리
15. **공식 `cloudflare/security-audit-skill` 기반 정적 보안 감사 `run-1` · `run-2` 완료 (대상 커밋 `6f0fcab`, 소스 무변경)**
    - **실행 조건**: 외부 서비스/운영 환경 비접속, macOS 15.6.1 호스트의 OS 강제 격리 샌드박스 6대 통제 및 셸 내 Java 21/Docker 미가용으로 **대상 코드 실행 전면 금지(정적 소스 독립 검증만 수행)** → 동적 실증 부재로 확정(`confirmed`)은 0건이며 소스 경로가 검증된 리드는 `needs_validation`(심각도 미부여)으로 기록
    - **`run-1` (`quick`, 20/20 소진, `incomplete: validation_budget_exhausted`)**:
      - 공식 검증기 통과: `validate-findings.cjs` (`PASS: 10 findings valid`), `validate-coverage-ledger.cjs` (`PASS: 14 coverage units valid`)
      - 검증 결과: `needs_validation` 8건(인증 3 + 카드/외부어댑터 5), `rejected` 2건(`card/reconnect-retains-stale-last-synced-at`, `config/hardcoded-db-password-fallback`), 미검증 잔여 후보 7건(4개 유닛)
    - **`run-2` (`quick` 범위 한정 후속 재검증, 19/20, `run_status: "complete"`, 미검증 0건)**:
      - 공식 검증기 통과: `validate-findings.cjs` (`PASS: 11 findings valid`), `validate-coverage-ledger.cjs` (`PASS: 14 coverage units valid`)
      - 필수 Final Coverage Critic(`critic-2`) 통과(`stop: true`), 형식 오류 `verifier-2-08` 폐기 후 신규 `verifier-2-08b` 재검증
      - 검증 결과: `needs_validation` **11건**(`run-1` 미검증 7건 최초 독립 검증 + 신규 탐지 1건 `deploy/mysql-healthcheck-root-password-cli-exposure` + `run-1` 인증 이월 3건 현재 소스 재검증), `rejected` 0건, `out_of_scope` 7개 유닛(`run-1` 기검증 3개 + 비운영 4개)
    - **산출물 저장 경로 (저장소 외부 아티팩트 루트)**:
      - `run-2`: `/Users/space/.gemini/antigravity-acp/brain/95858fac-2a57-4138-bd94-e8138d6a3fa1/security-audit/finguard-ai/run-2/` (`REPORT.md`, `NEEDS-VALIDATION.md`, `FINDINGS-DETAIL.md`, `findings.json`, `coverage-ledger.json`, `run-metadata.json`, `architecture.md`)
      - `run-1`: `/Users/space/.gemini/antigravity-acp/brain/95858fac-2a57-4138-bd94-e8138d6a3fa1/security-audit/finguard-ai/run-1/`
16. **1순위 보안 패치 7건(인증·암호화·컨테이너/인프라) 구현 및 Testcontainers 회귀·동시성 검증 완료**
    - **#1 `crypto/bcrypt-72-byte-utf8-truncation`**: `build.gradle` Spring Boot `3.4.3 → 3.4.5`(`spring-security-crypto:6.4.5`, CVE-2025-22228/CVE-2025-22234 패치), `@MaxUtf8Bytes(max = 72)` 커스텀 검증기(`MaxUtf8Bytes`, `MaxUtf8BytesValidator`)를 `SignupRequest`/`LoginRequest`에 적용 + `AuthService` UTF-8 72바이트 이중 방어
    - **#2 `deploy/mysql-0.0.0.0-plaintext-mitm-jdbc` & #3 `deploy/mysql-healthcheck-root-password-cli-exposure`**: `docker-compose.yml` MySQL `127.0.0.1` 루프백 바인딩 및 비루트 `MYSQL_PWD` 기반 헬스체크(`-p${MYSQL_ROOT_PASSWORD}` CLI 인자 제거), `application.yml` JDBC `sslMode` 프로퍼티화 + 운영 프로파일 `application-prod.yml`(`sslMode=VERIFY_IDENTITY`, `allowPublicKeyRetrieval=false`, Redis 인증·TLS 강제) 분리
    - **#4 `deploy/redis-unauthenticated-0.0.0.0-session-cache-exposure`**: `docker-compose.yml` Redis `127.0.0.1` 바인딩 + `stdin` 기반 `requirepass` 전달 및 `REDISCLI_AUTH` 헬스체크, `application.yml`/`.env.example` Redis 인증·TLS 프로퍼티 지원, `MonthlySummaryCacheService.evictUserSummaries` 사용자별 키 prefix(`finguard:summary:monthly:{userId}:`) 검증 추가
    - **#5 `auth/access-jwt-unrevoked-after-logout-or-deactivation`**: `AccessTokenRevocationStore`(Redis `jti` 블랙리스트 + 사용자별 단조 증가 `revokedBeforeMs` + Fail-Closed), `JwtTokenProvider` 밀리초 정밀 `iat_ms` 클레임 및 `AccessTokenClaims`, `JwtAuthenticationFilter` 폐기 확인 및 `UserRepository.findStatusById` 실시간 `UserStatus.ACTIVE` 검증, 로그아웃 시 Access JWT 폐기 + `MonthlySummaryCacheService.evictUserSummaries` 호출, 도메인·알림(`UserController`, `CardConnectionPersistenceService`, `BudgetService`, `AlertDetectionService`, `NotificationRetryPersistenceService`) `UserStatus.ACTIVE` 심층 방어(비활성 계정 대기 알림 `DEAD_LETTER` 종결)
    - **#6 `auth/refresh-token-non-atomic-rotation-race`**: `RefreshTokenStore.rotateIfMatches`에 Redis Lua CAS 원자적 비교-교체 적용(5스레드 동시 `/refresh` 경합 정확히 1건 성공 및 `/logout` 후 세션 부활 차단 검증)
    - **#7 `auth/login-pre-auth-account-status-oracle`**: `AuthService.login`에 더미 BCrypt 해시 비교 및 비밀번호 검증 이후 `validateActiveUser` 실행으로 사전 인증 403 상태 오라클·타이밍 차이 차단
    - **테스트 검증**: `docker compose config` 평문 미노출·루프백 바인딩 확인, `./gradlew test` 전체 **27/27 통과**(`core-api` 23/23 — 신규 `AuthSecurityHardeningIntegrationTest` 5건은 `--requirepass` Redis 7 포함 — + `mock-card-server` 4/4)

---

## 2. Git 커밋 및 푸시 현황
- 원격 저장소(`origin/main`) 기준 베이스 커밋: `6f0fcab` (`README.md` 최종 패키징 및 1~3주차 전체)
- 로컬 최신 작업: 1순위 보안 패치 7건 + 신규 통합 테스트(`AuthSecurityHardeningIntegrationTest`) 커밋 반영 (비추적 `skills/`는 커밋 제외 유지)

---

## 3. 로컬 환경 특이사항 (반드시 기억)
- **로컬 MySQL 포트**: `3308` 사용 중 (`finguard-mysql`, healthy). 현재 Flyway `V1` + `V2` 적용 완료 및 500,000건 벤치마크 데이터 적재 상태.
- **로컬 Redis 포트**: `6379` (`finguard-redis`). `docker-compose.yml`에 `REDIS_PASSWORD` 필수화가 적용되었으므로 로컬 `docker compose up` 재기동 전 루트 `.env`에 `REDIS_PASSWORD=<로컬비밀번호>` 추가 필요.
- **로컬 Docker Engine 29.x + Testcontainers 호환**:
  - `core-api/src/test/resources/docker-java.properties`에 `api.version=1.44` 설정 유지
- `.env.example`은 공유 템플릿이므로 기본값 `DB_PORT=3306` 유지
- **다음 패치·테스트 세션 전 확인 사항**: 셸 `PATH`/`JAVA_HOME`에 **JDK 21** 노출 여부(`java -version`) 및 **Docker 데몬 실행 상태**(`docker ps`) 확인 필요 (`./gradlew` 래퍼는 저장소 포함)

---

## 4. 보안 감사 후속 패치 백로그 및 다음 세션 핸드오프

> `run-1` + `run-2` 중복 제거 총 **16건의 `needs_validation` 리드** 중 **1순위 7건 완료**, 잔여 **2순위 9건** 진행 예정.

### [1순위 세션 — 완료] 인증 · 암호화 · 컨테이너/인프라 패치 (7/7 완료)
1. ~~**`crypto/bcrypt-72-byte-utf8-truncation`**~~ *(완료)*
2. ~~**`deploy/mysql-0.0.0.0-plaintext-mitm-jdbc`**~~ *(완료)*
3. ~~**`deploy/mysql-healthcheck-root-password-cli-exposure`**~~ *(완료)*
4. ~~**`deploy/redis-unauthenticated-0.0.0.0-session-cache-exposure`**~~ *(완료)*
5. ~~**`auth/access-jwt-unrevoked-after-logout-or-deactivation`**~~ *(완료)*
6. ~~**`auth/refresh-token-non-atomic-rotation-race`**~~ *(완료)*
7. ~~**`auth/login-pre-auth-account-status-oracle`**~~ *(완료)*

### [2순위 세션 — 다음 작업] 가용성 · DoS · 카드 동기화 · 외부 어댑터 패치 (9건)
8. **`dos/notification-retry-stuck-processing-no-lease-recovery`**: `notification_retries` 리스 만료 컬럼/복구 쿼리 추가 및 `NotificationRetryScheduler.processDueRetries` 항목별 `try/catch` 격리
9. **`dos/transaction-query-amplification-hikari-starvation`**: `merchantKeyword` 길이 상한 및 LIKE 와일드카드(`%`, `_`, `\`) 이스케이프, `page`/기간(`from`~`to`) 상한, `TransactionPageResponse.of` `page + 1` int 오버플로우 수정, JDBC/JPA 쿼리 타임아웃 설정
10. **`dos/alert-analyze-unbounded-heap-db-and-async-queue-exhaustion`**: `AlertDetectionService` 분석 기간 상한·페이지/청크 처리·`alerts(transaction_id, alert_type)` 유니크 제약(Flyway `V3`), `AsyncConfig` 거부 정책 보완 및 테넌트 공정성 개선
11. **`dos/card-sync-unbounded-heap-buffering-and-concurrent-sync-amplification`**: `CardAAdapter`/`CardBAdapter` 총 건수·페이지당 건수·전체 데드라인 상한 및 커서 순환 집합(`Set`) 탐지, 카드별 동시 동기화 배타 락 적용
12. **`run-1` 카드/외부어댑터 이월 5건** (`run-1/NEEDS-VALIDATION.md` 참조):
    - `card/cross-user-shared-card-token-registration`
    - `card/disconnect-sync-toctou-resurrection`
    - `card/external-cursor-uri-template-injection`
    - `card/external-tx-unvalidated-batch-poison-pill`
    - `card/resilience4j-cross-tenant-bulkhead-cb-dos`

### [하드닝 권고 4건 및 향후 작업]
- `AesCryptoService` AES-GCM/HMAC-SHA256 키 파생 분리(HKDF) 및 GCM AAD 바인딩, 운영 프로파일 Swagger UI 비활성화, 외부 카드 `baseUrl` 운영 프로파일 `https://` 스킴 강제 (`application-prod.yml`의 `org.hibernate.SQL: warn`은 1순위에서 선반영)
- 패치 + Testcontainers 회귀 테스트 통과 후 새 커밋 기준 `run-3` 재감사 수행 (선택: 4주차 `LLM_API_KEY` 요약 기능 또는 GitHub Actions CI)

