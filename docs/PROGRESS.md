# FinGuard AI — 프로젝트 진행 현황 (Memory & Handoff)

> 새 대화를 시작할 때 이 문서를 먼저 확인해 현재 진행 상태와 로컬 환경 결정을 이어갑니다.  
> 마지막 업데이트: 2026-12-08 19:50 (1~3주차 전체 구현·성능/장애 Before/After 실측·포트폴리오 `README.md` 패키징 완료)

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

---

## 2. Git 커밋 및 푸시 현황
- 원격 저장소(`origin/main`) 반영 완료: `fbfeec7` ~ `120d95f` (1~3주차 구현·벤치마크·문서 전체)
- 마무리 패키징 커밋: `README.md` 작성 및 `docs/PROGRESS.md` 최종 갱신

---

## 3. 로컬 환경 특이사항 (반드시 기억)
- **로컬 MySQL 포트**: `3308` 사용 중 (`finguard-mysql`, healthy). 현재 Flyway `V1` + `V2` 적용 완료 및 500,000건 벤치마크 데이터 적재 상태.
- **로컬 Redis 포트**: `6379` (`finguard-redis`, healthy)
- **로컬 Docker Engine 29.x + Testcontainers 호환**:
  - `core-api/src/test/resources/docker-java.properties`에 `api.version=1.44` 설정 유지
- `.env.example`은 공유 템플릿이므로 기본값 `DB_PORT=3306` 유지

---

## 4. 완료 상태 및 향후 확장 여지 (선택)
- **1~3주차 핵심 범위 및 포트폴리오 패키징 완료** (`core-api` 18건 + `mock-card-server` 4건 테스트 전체 통과)
- 향후 확장 시(선택): `.env.example`에 예약된 `LLM_API_KEY` 기반 지출 리포트/이상거래 자연어 요약(4주차 옵션) 또는 GitHub Actions CI 워크플로우 추가 검토 가능
