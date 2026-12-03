-- ============================================================================
-- FinGuard AI 1주차 초기 스키마 (V1__init.sql)
-- 대상 RDBMS: MySQL 8.0 (InnoDB, utf8mb4_0900_ai_ci, UTC)
-- 구성 테이블(6개):
--   1. users                : 회원 계정
--   2. card_connections     : 외부 카드사 연동 정보 (AES-256 암호화 토큰 보관)
--   3. transactions         : 카드 거래내역 (배치 수집 및 분석 대상)
--   4. budgets              : 월별·카테고리별 지출 예산
--   5. alerts               : 이상거래 탐지 및 예산 초과 알림 이력
--   6. notification_retries : @Async 비동기 알림 발송 실패 재시도 큐 테이블
--
-- [성능 실험 가드레일]
--   transactions 테이블에는 3주차 Before 성능 측정을 보호하기 위해
--   조회/집계용 복합·커버링 인덱스를 절대 미리 추가하지 않는다. (V2로 분리 적용)
-- ============================================================================

-- 1. 회원 테이블
CREATE TABLE users (
    id            BIGINT       NOT NULL AUTO_INCREMENT COMMENT '회원 PK',
    email         VARCHAR(100) NOT NULL COMMENT '로그인 이메일 (고유)',
    password_hash VARCHAR(255) NOT NULL COMMENT 'BCrypt 비밀번호 해시',
    name          VARCHAR(50)  NOT NULL COMMENT '회원 이름',
    role          VARCHAR(20)  NOT NULL DEFAULT 'USER' COMMENT '권한 (USER, ADMIN)',
    status        VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' COMMENT '계정 상태 (ACTIVE, INACTIVE, WITHDRAWN)',
    created_at    DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '생성 시각 (UTC)',
    updated_at    DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '수정 시각 (UTC)',
    PRIMARY KEY (id),
    CONSTRAINT uk_users_email UNIQUE (email)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='FinGuard AI 회원';

-- 2. 외부 카드사 연동 테이블
CREATE TABLE card_connections (
    id                   BIGINT       NOT NULL AUTO_INCREMENT COMMENT '카드 연동 PK',
    user_id              BIGINT       NOT NULL COMMENT '회원 FK',
    card_company         VARCHAR(30)  NOT NULL COMMENT '카드사 코드 (CARD_A, CARD_B)',
    card_alias           VARCHAR(50)  NOT NULL COMMENT '사용자 지정 카드 별칭',
    masked_card_number   VARCHAR(30)  NOT NULL COMMENT '마스킹 카드번호 (예: 1234-****-****-5678)',
    encrypted_card_token VARCHAR(512) NOT NULL COMMENT 'AES-256 암호화된 카드 식별 토큰 (평문 노출 금지)',
    token_fingerprint    VARCHAR(64)  NOT NULL COMMENT '중복 연동 방지용 카드 토큰 SHA-256 지문',
    status               VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE' COMMENT '연동 상태 (ACTIVE, DISCONNECTED, SYNC_FAILED)',
    last_synced_at       DATETIME(6)  NULL COMMENT '마지막 성공 증분 동기화 시각 (UTC)',
    created_at           DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '생성 시각 (UTC)',
    updated_at           DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '수정 시각 (UTC)',
    PRIMARY KEY (id),
    CONSTRAINT uk_card_connections_user_fingerprint UNIQUE (user_id, token_fingerprint),
    CONSTRAINT fk_card_connections_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='외부 카드사 연동 정보';

-- 3. 카드 거래내역 테이블
-- 주의: 3주차 Before 성능 측정(Full Scan / Filesort 병목 재현)을 위해
-- (user_id, transacted_at), (user_id, category, transacted_at) 등 복합·커버링 인덱스를 추가하지 않음
CREATE TABLE transactions (
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '거래내역 PK',
    user_id            BIGINT       NOT NULL COMMENT '회원 FK (조회 시 조인 제거용 반정규화)',
    card_connection_id BIGINT       NOT NULL COMMENT '카드 연동 FK',
    external_tx_id     VARCHAR(100) NOT NULL COMMENT '외부 카드사 거래 고유 ID',
    merchant_name      VARCHAR(100) NOT NULL COMMENT '가맹점명',
    category           VARCHAR(30)  NOT NULL COMMENT '지출 카테고리 (FOOD, TRANSPORT, SHOPPING, UTILITY, HEALTH, ENTERTAINMENT, ETC)',
    amount             BIGINT       NOT NULL COMMENT '거래 금액 (원 단위 정수)',
    currency           VARCHAR(10)  NOT NULL DEFAULT 'KRW' COMMENT '통화 코드',
    status             VARCHAR(20)  NOT NULL COMMENT '거래 상태 (APPROVED, CANCELED)',
    transacted_at      DATETIME(6)  NOT NULL COMMENT '카드 승인/결제 시각 (UTC)',
    created_at         DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '적재 시각 (UTC)',
    updated_at         DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '수정 시각 (UTC)',
    PRIMARY KEY (id),
    CONSTRAINT uk_transactions_card_external UNIQUE (card_connection_id, external_tx_id),
    CONSTRAINT chk_transactions_amount CHECK (amount >= 0),
    CONSTRAINT fk_transactions_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_transactions_card_connection FOREIGN KEY (card_connection_id) REFERENCES card_connections (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='카드 거래내역';

-- 4. 월별·카테고리별 예산 테이블
CREATE TABLE budgets (
    id                      BIGINT      NOT NULL AUTO_INCREMENT COMMENT '예산 PK',
    user_id                 BIGINT      NOT NULL COMMENT '회원 FK',
    budget_month            VARCHAR(7)  NOT NULL COMMENT '예산 대상 연월 (YYYY-MM)',
    category                VARCHAR(30) NOT NULL COMMENT '대상 카테고리 (TOTAL 또는 지출 카테고리)',
    limit_amount            BIGINT      NOT NULL COMMENT '월 예산 한도 금액 (원 단위 정수)',
    alert_threshold_percent INT         NOT NULL DEFAULT 80 COMMENT '경고 알림 발송 임계치 (%)',
    created_at              DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '생성 시각 (UTC)',
    updated_at              DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '수정 시각 (UTC)',
    PRIMARY KEY (id),
    CONSTRAINT uk_budgets_user_month_category UNIQUE (user_id, budget_month, category),
    CONSTRAINT chk_budgets_limit_amount CHECK (limit_amount > 0),
    CONSTRAINT chk_budgets_threshold_percent CHECK (alert_threshold_percent BETWEEN 1 AND 100),
    CONSTRAINT fk_budgets_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='월별·카테고리별 지출 예산';

-- 5. 이상거래 및 예산 초과 알림 이력 테이블
CREATE TABLE alerts (
    id             BIGINT       NOT NULL AUTO_INCREMENT COMMENT '알림 PK',
    user_id        BIGINT       NOT NULL COMMENT '회원 FK',
    transaction_id BIGINT       NULL COMMENT '연관 거래내역 FK (월 예산 알림 등은 NULL 허용)',
    alert_type     VARCHAR(30)  NOT NULL COMMENT '알림 유형 (ANOMALY_HIGH_AMOUNT, ANOMALY_RAPID_REPEAT, ANOMALY_NIGHT_SPEND, BUDGET_WARNING, BUDGET_EXCEEDED)',
    severity       VARCHAR(20)  NOT NULL COMMENT '심각도 (INFO, WARNING, CRITICAL)',
    title          VARCHAR(150) NOT NULL COMMENT '알림 제목',
    message        VARCHAR(500) NOT NULL COMMENT '알림 상세 내용',
    status         VARCHAR(20)  NOT NULL DEFAULT 'UNREAD' COMMENT '읽음 상태 (UNREAD, READ, DISMISSED)',
    read_at        DATETIME(6)  NULL COMMENT '알림 확인 시각 (UTC)',
    created_at     DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '생성 시각 (UTC)',
    updated_at     DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '수정 시각 (UTC)',
    PRIMARY KEY (id),
    INDEX idx_alerts_user_status_created (user_id, status, created_at),
    CONSTRAINT fk_alerts_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_alerts_transaction FOREIGN KEY (transaction_id) REFERENCES transactions (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='이상거래 및 예산 초과 알림 이력';

-- 6. 비동기 알림 발송 재시도 테이블 (@Async + DB 기반 경량 재시도)
CREATE TABLE notification_retries (
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '알림 재시도 PK',
    alert_id           BIGINT       NOT NULL COMMENT '알림 FK',
    channel            VARCHAR(20)  NOT NULL COMMENT '발송 채널 (EMAIL, PUSH, WEBHOOK)',
    status             VARCHAR(20)  NOT NULL DEFAULT 'PENDING' COMMENT '발송 상태 (PENDING, PROCESSING, SENT, FAILED, DEAD_LETTER)',
    retry_count        INT          NOT NULL DEFAULT 0 COMMENT '현재 재시도 횟수',
    max_retries        INT          NOT NULL DEFAULT 3 COMMENT '최대 허용 재시도 횟수',
    next_retry_at      DATETIME(6)  NOT NULL COMMENT '다음 재시도 예정 시각 (UTC)',
    last_error_message VARCHAR(500) NULL COMMENT '직전 발송 실패 오류 메시지',
    sent_at            DATETIME(6)  NULL COMMENT '최종 발송 성공 시각 (UTC)',
    created_at         DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) COMMENT '생성 시각 (UTC)',
    updated_at         DATETIME(6)  NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6) COMMENT '수정 시각 (UTC)',
    PRIMARY KEY (id),
    CONSTRAINT uk_notification_retries_alert_channel UNIQUE (alert_id, channel),
    CONSTRAINT chk_notification_retries_count CHECK (retry_count >= 0 AND max_retries >= 0),
    INDEX idx_notification_retries_status_next_retry (status, next_retry_at),
    CONSTRAINT fk_notification_retries_alert FOREIGN KEY (alert_id) REFERENCES alerts (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='비동기 알림 발송 재시도 관리';
