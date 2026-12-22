-- ============================================================================
-- FinGuard AI 2순위 보안·가용성 강화 마이그레이션 (V3__security_hardening_constraints_and_leases.sql)
-- 대상 RDBMS: MySQL 8.0 (InnoDB, utf8mb4_0900_ai_ci, UTC)
--
-- [적용 항목]
--   1. notification_retries: PROCESSING 리스 만료 시각(processing_expires_at) 및 복구 인덱스 추가
--      -> 워커 크래시/DB 장애로 영구 고착된 PROCESSING 행을 스케줄러가 안전하게 회수
--   2. alerts: 거래 기반 이상거래 알림 유니크 제약(uk_alerts_transaction_type) 추가
--      -> 동시 분석 요청 시 동일 거래·동일 유형 알림 중복 생성을 DB 레벨에서 차단
--      -> MySQL InnoDB는 NULL 중복을 허용하므로 transaction_id가 NULL인 예산 알림에는 영향 없음
--   3. card_connections: 낙관적 잠금 version 컬럼 및 타 계정 활성 토큰 중복 검증용 인덱스 추가
--      -> 동기화/해지 TOCTOU 상태 부활 방지 및 교차 사용자 카드 토큰 중복 연동 차단 지원
-- ============================================================================

ALTER TABLE notification_retries
    ADD COLUMN processing_expires_at DATETIME(6) NULL COMMENT 'PROCESSING 리스 만료 시각 (UTC)' AFTER next_retry_at,
    ADD INDEX idx_notification_retries_status_lease (status, processing_expires_at);

ALTER TABLE alerts
    ADD CONSTRAINT uk_alerts_transaction_type UNIQUE (transaction_id, alert_type);

ALTER TABLE card_connections
    ADD COLUMN version BIGINT NOT NULL DEFAULT 0 COMMENT '낙관적 잠금 버전' AFTER last_synced_at,
    ADD INDEX idx_card_connections_fingerprint_status (token_fingerprint, status);
