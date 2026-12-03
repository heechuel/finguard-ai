# FinGuard AI — 프로젝트 진행 현황 (Memory & Handoff)

> 새 대화를 시작할 때 이 문서를 먼저 확인해 현재 진행 상태와 로컬 환경 결정을 이어갑니다.  
> 마지막 업데이트: 2026-12-03 (6개 테이블 JPA 엔티티 매핑 및 Testcontainers `ddl-auto: validate` 검증 완료)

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
     - `finguard.security.*` (Access 30분 / Refresh 7일 / 32바이트 Base64 JWT·AES 키), `finguard.external.mock-card-base-url`
4. **Git & GitHub 초기 푸시 완료**
   - 원격 저장소: `https://github.com/heechuel/finguard-ai` (**Private**)
   - 브랜치: `main` → `origin/main` 추적 설정
   - 기준 커밋: `fbfeec7` (`chore: FinGuard AI 멀티모듈 초기 구조 및 인프라 설정`)
   - 커밋 제외 유지: `.env`, `.idea/`, `*.iml`, `.gradle/`, `build/`, `skills/`
5. **1주차 6개 테이블 초기 스키마 DDL 작성 및 Flyway 적용 검증 (`V1__init.sql`, 커밋 `41bba1e`)**
   - 파일: `core-api/src/main/resources/db/migration/V1__init.sql`
   - 6개 테이블: `users`, `card_connections`, `transactions`, `budgets`, `alerts`, `notification_retries`
   - 핵심 설계 포인트:
     - 금액 `BIGINT`(원 단위 정수), 시각 `DATETIME(6)`(UTC), 상태/카테고리 `VARCHAR` + Java `Enum` 기준, Hibernate 6 `ddl-auto: validate` 호환(`CHAR`·`TINYINT(1)` 회피)
     - `card_connections`: AES-256 암호화 토큰(`encrypted_card_token`) + 중복 연동 방지용 SHA-256 지문(`token_fingerprint`, `UNIQUE (user_id, token_fingerprint)`)
     - `transactions`: 배치 수집 멱등성용 `UNIQUE (card_connection_id, external_tx_id)`만 구성, **조회/집계용 복합·커버링 인덱스 미생성(3주차 Before 측정 보호)**
     - `notification_retries`: Kafka/RabbitMQ 없이 `@Async` + DB 재시도 스케줄러용 `(status, next_retry_at)` 인덱스 및 `(alert_id, channel)` 중복 발송 방지 유니크 제약
   - 로컬 MySQL(`finguard-mysql`, 포트 `3308`)에서 placeholder `flyway_schema_history` 초기화 후 `core-api` 기동으로 Flyway `V1` 마이그레이션 성공(`checksum: 434929319`), 6개 테이블·제약조건·인덱스·UTF-8 코멘트 정상 생성 검증 완료
6. **6개 테이블 JPA 엔티티 매핑 및 Testcontainers(MySQL 8.0) 정합성 검증 완료**
   - 공통 기반: `JpaAuditingConfig` (`@WebMvcTest` 슬라이스 테스트 분리를 위해 `@EnableJpaAuditing` 분리), `BaseTimeEntity` (UTC `Instant` `createdAt`/`updatedAt`)
   - 6개 도메인 엔티티 + 12개 Enum 구현:
     - `User` (`UserRole`, `UserStatus`)
     - `CardConnection` (`CardCompany`, `CardConnectionStatus`) — 민감 정보 유출 방지를 위해 `@ToString` 금지
     - `Transaction` (`TransactionCategory`, `TransactionStatus`) — `V1` 성능 실험 보호를 위해 복합/커버링 `@Index` 미선언
     - `Budget` (`BudgetCategory`) — 한도/임계치 도메인 불변식 검증 포함
     - `Alert` (`AlertType`, `AlertSeverity`, `AlertStatus`)
     - `NotificationRetry` (`NotificationChannel`, `NotificationStatus`) — `recordFailure()` 재시도/DEAD_LETTER 전이 캡슐화
   - 모든 연관관계 `@ManyToOne(fetch = FetchType.LAZY)` 단방향 중심 설계, 무분별한 `@Setter` 배제
   - `EntitySchemaValidationTest` (Testcontainers MySQL 8.0 + Flyway + Hibernate `ddl-auto: validate` + 6개 엔티티 영속화/재조회/Auditing) `./gradlew :core-api:test` 통과 완료

---

## 2. 로컬 환경 특이사항 (반드시 기억)
- **로컬 MySQL 포트**: `3308` 사용 중 (로컬 `.env`에 `DB_PORT=3308` 설정)
  - `3306`: 호스트 점유 중
  - `3307`: 다른 프로젝트 컨테이너(`changdae-site-mysql-1`) 사용 중
  - `3308`: `finguard-mysql` 할당 (`0.0.0.0:3308 -> 3306/tcp`, healthy 확인)
- **로컬 Redis 포트**: `6379` (`finguard-redis`, `0.0.0.0:6379 -> 6379/tcp`, healthy 확인)
- **로컬 Docker Engine 29.x + Testcontainers 호환**:
  - 로컬 Docker Engine `29.10.1` (`MinAPI=1.40`) 환경에서 Testcontainers `1.20.5`(`docker-java` 기본 API `1.32`) 400 오류 방지를 위해 `core-api/src/test/resources/docker-java.properties`에 `api.version=1.44` 설정 완료
- `.env.example`은 공유 템플릿이므로 기본값 `DB_PORT=3306` 유지

---

## 3. 다음 작업 예정 (Next Steps)
1. 공통 응답/예외 처리 및 인증·암호화 기반 구현 (Spring Security + JJWT + AES-256 + `users` 회원가입/로그인/리프레시 API)
2. `mock-card-server` 인메모리(`ConcurrentHashMap`) 기반 Mock 카드사 A/B API 구현
3. `core-api` 카드 연동 및 거래내역 증분 동기화(`RestClient` + `JdbcTemplate` 배치 적재) 구현


