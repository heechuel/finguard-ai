# FinGuard AI — Project Engineering Rules

## 1. 언어 및 응답 원칙
- 모든 설명, 계획(Plan), 코드 주석, 커밋 메시지 초안은 한국어로 작성한다.
- 코드를 작성하기 전, 설계 선택 근거(면접 방어 포인트)를 2~3줄로 먼저 요약한다.

## 2. 기술 스택 (임의 변경 금지)
- Java 21, Spring Boot 3.x, Gradle 멀티모듈(`core-api`, `mock-card-server`)
- DB/Cache: MySQL 8.0 (InnoDB, UTC), Redis 7, Flyway
- ORM/SQL: Spring Data JPA + QueryDSL + 대량 배치 전용 JdbcTemplate
- HTTP Client: Spring `RestClient` (`WebClient`, `RestTemplate` 사용 금지)
- Test: JUnit 5 + Testcontainers(MySQL 8.0, Redis) — **H2 인메모리 DB 절대 사용 금지**

## 3. 엄격한 Scope Cut (아래 기능 절대 제안/구현 금지)
- 소셜 로그인(OAuth2), 회원가입 이메일 인증, 비밀번호 찾기
- Kafka / RabbitMQ 등 메시지 브로커 (비동기 알림은 `@Async` + DB 재시도 테이블로 처리)
- 커스텀 프론트엔드 UI (Swagger UI로 검증)
- `mock-card-server` 모듈에 JPA/DB 의존성 추가 금지 (인메모리 `ConcurrentHashMap`만 사용)

## 4. 성능·보안 핵심 가드레일 (Before/After 실험 보호)
- `V1__init.sql`의 `transactions` 테이블에 성능 튜닝용 복합/커버링 인덱스를 미리 추가하지 말 것 (3주차 Before 측정 후 `V2`로 분리 적용).
- 1주차 `RestClient`에 Resilience4j를 미리 붙이지 말 것 (3주차 스레드 고갈 Before 측정 후 적용).
- 외부 API 호출(`RestClient`)을 절대 `@Transactional` 메서드 안에 넣지 말 것 (DB 커넥션 고갈 방지).
- 금액은 `long`/`Long`(`BIGINT`), 시각은 UTC `Instant`/`LocalDateTime`(`DATETIME(6)`), 상태는 `VARCHAR` + Java `Enum`을 사용한다.
- 카드 식별 토큰 평문을 로그(`log.info` 등)나 API 응답에 절대 출력하지 않는다.

## 5. 작업 컨텍스트 연속성
- 새 대화를 시작하거나 현재 진행 상태를 확인할 때는 `docs/PROGRESS.md`를 먼저 읽어 이전 결정사항과 다음 작업을 이어간다.
- 주요 마일스톤(기능 구현, 인프라 변경, 커밋 등)이 끝나면 `docs/PROGRESS.md`를 최신 상태로 갱신한다.

