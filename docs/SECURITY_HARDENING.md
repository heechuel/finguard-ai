# FinGuard AI — 보안·동시성·가용성 하드닝 정리

> 금융 거래내역·카드 토큰을 다루는 백엔드 서비스 특성상, 기능 구현과 성능 튜닝 이후 **인증·세션, 암호화·인프라, 카드 동기화 동시성, DoS·가용성** 4개 영역의 잠재 취약점을 점검하고 코드·스키마·테스트(`Testcontainers`) 레벨에서 보강한 내역입니다.

---

## 1. 인증 · 세션 · 암호화 보안

| 항목 | 기존 리스크 | 적용한 대책 | 주요 구현 위치 |
|---|---|---|---|
| **BCrypt 72바이트 UTF-8 절삭 대응** | BCrypt는 72바이트 초과 입력을 절삭해 비밀번호 충돌 가능성이 있으며, 구버전 `spring-security-crypto` 취약점(CVE-2025-22228/22234) 노출 위험 | Spring Boot `3.4.5`(`spring-security-crypto:6.4.5`) 업그레이드, `@MaxUtf8Bytes(max = 72)` 커스텀 검증기 적용 및 `AuthService` 이중 검증 | `build.gradle`, `MaxUtf8BytesValidator`, `AuthService` |
| **Access JWT 즉시 폐기 (Fail-Closed)** | 로그아웃·계정 비활성화 이후에도 Access JWT 만료(30분) 전까지 API 호출 가능 | Redis 기반 `AccessTokenRevocationStore` 도입(개별 `jti` 블랙리스트 + 사용자별 단조 증가 `revokedBeforeMs` Lua 갱신, 단일 `MGET` 검증, Redis 오류 시 Fail-Closed 차단) + `JwtAuthenticationFilter`의 실시간 `UserStatus.ACTIVE` 확인 | `AccessTokenRevocationStore`, `JwtTokenProvider`, `JwtAuthenticationFilter` |
| **Refresh Token 원자적 회전 (Lua CAS)** | 동시 `/auth/refresh` 요청 경합 시 이중 토큰 발급 및 선행 `/auth/logout` 세션 부활 가능 | Redis Lua CAS(`rotateIfMatches`)로 기존 지문 존재·일치 검증과 교체를 단일 원자 연산으로 처리 | `RefreshTokenStore`, `AuthService` |
| **사전 인증 계정 상태 오라클 차단** | 미등록 이메일·비활성 계정 여부에 따라 응답 코드(403 vs 401)나 BCrypt 연산 시간 차이 발생 | 로그인 시 미등록/비활성 계정에도 더미 BCrypt 해시 비교를 먼저 수행하고, 비밀번호 검증 통과 후에만 계정 상태 검증 | `AuthService.login` |
| **비활성 계정 심층 방어** | 필터 통과 직후 비활성화된 계정으로 카드·예산·알림 작업 진행 가능 | 주요 도메인 서비스 및 비동기 알림 발송 단계(`NotificationRetryPersistenceService`)에서 `UserStatus.ACTIVE` 재검증(비활성 계정 대기 알림은 `DEAD_LETTER` 종결) | `UserController`, `CardConnectionPersistenceService`, `BudgetService`, `AlertDetectionService`, `NotificationRetryPersistenceService` |

---

## 2. 인프라 · 컨테이너 · 운영 프로파일 분리

| 항목 | 적용한 대책 | 주요 구현 위치 |
|---|---|---|
| **로컬 DB/Redis 루프백 바인딩** | MySQL(`3306`)·Redis(`6379`) 포트를 `127.0.0.1`로 제한해 외부 네트워크 노출 차단 | `docker-compose.yml` |
| **헬스체크·실행 인자 비밀번호 노출 차단** | MySQL 헬스체크에서 `-p$MYSQL_ROOT_PASSWORD` CLI 인자를 제거하고 비루트 `MYSQL_PWD` 사용, Redis는 `stdin`으로 `requirepass` 전달 및 `REDISCLI_AUTH` 헬스체크 적용 | `docker-compose.yml` |
| **운영(`prod`) 프로파일 TLS·인증·Swagger 차단** | 로컬 기본 설정과 분리된 `application-prod.yml`에서 MySQL `sslMode=VERIFY_IDENTITY`, `allowPublicKeyRetrieval=false`, Redis 비밀번호·TLS(`ssl.enabled=true`), `org.hibernate.SQL: warn` 및 Swagger UI/OpenAPI 비활성화 강제 | `core-api/src/main/resources/application-prod.yml`, `application.yml` |
| **캐시 무효화 키 prefix 검증** | 월별 집계 캐시 무효화 시 사용자별 Set에서 조회된 키가 `finguard:summary:monthly:{userId}:` prefix와 일치하는 경우에만 `UNLINK` 수행 | `MonthlySummaryCacheService` |

---

## 3. 카드 연동 · 동기화 동시성 및 외부 어댑터 보호

| 항목 | 기존 리스크 | 적용한 대책 | 주요 구현 위치 |
|---|---|---|---|
| **Redis 분산 락 기반 동시 동기화 직렬화** | 동일 카드에 대한 동시 동기화 요청이 외부 호출·배치 적재를 중복 증폭 | `RedisDistributedLock`(`SET NX PX` + Lua 소유자 토큰 검증 해제)으로 카드 연동·동기화 직렬화(중복 동기화 시 `409 CARD_SYNC_IN_PROGRESS`) | `RedisDistributedLock`, `CardSyncService`, `CardConnectionService` |
| **교차 사용자 카드 토큰 중복 등록 차단** | 서로 다른 계정이 동일한 활성 외부 카드 토큰을 중복 연동 가능 | `idx_card_connections_fingerprint_status(token_fingerprint, status)` 추가 및 분산 락 + `FOR UPDATE` 검증으로 타 계정 활성 토큰 등록 차단(`409`) | `V3__security_hardening_constraints_and_leases.sql`, `CardConnectionPersistenceService` |
| **해지·동기화 TOCTOU 상태 부활 방지** | 카드 해지(`DISCONNECTED`)와 동기화 완료가 겹치면 해지된 카드가 다시 활성화되거나 `last_synced_at`이 역행 | `CardConnection` `@Version` 낙관적 잠금 + `findByIdAndUserIdForUpdate` 비관적 잠금 + `DISCONNECTED` 상태 가드 및 `lastSyncedAt` 단조 증가 보장 | `CardConnection`, `CardConnectionPersistenceService` |
| **외부 커서 URI 인젝션·순환·독성 레코드 차단** | 외부 응답 커서에 `{...}` URI 템플릿 문자가 포함되거나 다단계 순환 커서·비정상 거래 레코드 유입 시 장애/무한 루프 | Map 기반 URI 변수 바인딩으로 `{...}` 인젝션 차단, 커서 길이(256자)·`visitedCursors` `Set` 순환 탐지, 동기화 페이지/건수/데드라인 상한(`100p / 5,000건 / 15s`), `ExternalTransaction.validateAndCreate`로 독성 레코드 격리 스킵 | `CardAAdapter`, `CardBAdapter`, `ExternalTransaction`, `TransactionBatchRepository` |
| **테넌트 간 Bulkhead 공정성 및 상태 오염 방지** | 단일 사용자가 전역 Bulkhead 슬롯을 독점해 타 사용자 기아 유발, 4xx/로컬 거절 시 정상 카드가 `SYNC_FAILED`로 오염 | `(company, userId)` 단위 동시 호출 상한(`429 EXTERNAL_CARD_USER_CONCURRENCY_LIMIT`), 어댑터 `4xx`는 서킷 미집계 `BusinessException` 분리, 로컬 격리 거절(`CIRCUIT_OPEN`/`BULKHEAD_FULL`/`USER_CONCURRENCY_LIMIT`/`SYNC_IN_PROGRESS`/`DISCONNECTED`) 시 `SYNC_FAILED` 덮어쓰기 차단 | `ExternalCardResilienceExecutor`, `CardSyncService` |

---

## 4. DB · API 가용성 및 알림 Outbox 리스 복구

| 항목 | 적용한 대책 | 주요 구현 위치 |
|---|---|---|
| **알림 `PROCESSING` 고착 자동 회수** | `notification_retries`에 `processing_expires_at` 컬럼 및 `(status, processing_expires_at)` 인덱스 추가(`V3`). 스케줄러 폴링 전 리스 만료 행을 자동 회수(한도 초과 `DEAD_LETTER`, 미달 `PENDING` 재큐잉)하고 항목별 예외 격리 | `V3__security_hardening_constraints_and_leases.sql`, `NotificationRetryPersistenceService`, `NotificationRetryScheduler`, `NotificationDispatchService` |
| **거래내역 조회 증폭·커넥션 고갈 방어** | Offset `page <= 500` 상한(딥 페이지는 Keyset `/cursor` 안내), 조회 기간 최대 `366일`, `merchantKeyword <= 50자`, `@Transactional(readOnly = true, timeout = 5)`, LIKE 와일드카드(`!`, `%`, `_`) 이스케이프, `long` 연산으로 페이지 오버플로우 차단 | `TransactionQueryService`, `TransactionQueryRepositoryImpl`, `TransactionPageResponse` |
| **이상거래 분석 힙/DB/비동기 큐 폭주 방어** | 분석 기간 `93일` 상한, `User` `FOR UPDATE` 사용자 단위 직렬화 + `UNIQUE(transaction_id, alert_type)` DB 멱등성(`V3`), `Slice` 청크 스캔(500건 × 최대 20청크), `findExistingKeysByTransactionIdIn` 배치 조회로 N+1 제거, 즉시 비동기 발행 예산(50건) 초과분 스케줄러 이관 및 `AsyncConfig` 거부 시 DB 재시도 폴백 | `AlertDetectionService`, `AlertRepository`, `TransactionRepository`, `AsyncConfig` |
| **JDBC / JPA 타임아웃 상한 설정** | MySQL JDBC `connectTimeout=3000&socketTimeout=10000`, JPA `jakarta.persistence.query.timeout: 5000` 적용 | `application.yml`, `application-prod.yml` |

---

## 5. 통합 · 동시성 테스트 검증 (`Testcontainers`)

실제 MySQL 8.0 및 인증(`--requirepass`) 활성화 Redis 7 컨테이너 환경에서 아래 보안·동시성 시나리오를 자동화 테스트로 검증했습니다.

- **`AuthSecurityHardeningIntegrationTest` (5건)**: UTF-8 72바이트 초과 비밀번호 차단, 로그아웃 후 Access JWT 즉시 거부, 5스레드 동시 `/refresh` 경합 시 정확히 1건만 성공 및 `/logout` 후 세션 부활 차단, 미등록/비활성 계정 상태 오라클 차단, 비활성 계정 접근·알림 차단
- **`CardSyncSecurityHardeningIntegrationTest` (6건)**: 타 사용자 활성 카드 토큰 교차 등록 차단, 동일 카드 동시 동기화 `409` 차단, 해지·동기화 경합 시 `DISCONNECTED` 상태 부활 방지, URI 템플릿 커서 인젝션 및 순환 커서 차단, 독성 거래 레코드 격리 스킵, 사용자별 동시 호출 제한(`429`) 및 `SYNC_FAILED` 오염 방지
- **`NotificationAndQueryHardeningIntegrationTest` (3건)**: 만료된 `PROCESSING` 리스 자동 회수(`PENDING`/`DEAD_LETTER`), 거래 조회 `page > 500`·기간 초과·LIKE 와일드카드 이스케이프 검증, 이상거래 분석 동시 실행 멱등성 및 기간 상한 검증
- **`CardResilienceIntegrationTest` (4건)**: 일시적 503 재시도 복구, 연속 503 서킷 `OPEN` 및 타 카드사(`CARD_B`) 격리, 401 인증 오류 서킷 제외, Read Timeout 미재시도(Retry Storm 차단)
