-- ============================================================================
-- FinGuard AI 3주차 DB 성능 벤치마크용 50만 건 거래내역 시드 스크립트
-- 대상: 로컬 Docker MySQL 8.0 (finguard-mysql)
-- 구성: 벤치마크 회원 10명 x 카드 2개 x 회원당 50,000건 = 총 500,000건
-- ============================================================================

SET SESSION sql_safe_updates = 0;

-- 기존 벤치마크 데이터가 있으면 깔끔하게 초기화 (일반 사용자 데이터 보존)
DELETE t FROM transactions t
JOIN users u ON u.id = t.user_id
WHERE u.email LIKE 'bench%@finguard.ai';

DELETE c FROM card_connections c
JOIN users u ON u.id = c.user_id
WHERE u.email LIKE 'bench%@finguard.ai';

DELETE FROM users
WHERE email LIKE 'bench%@finguard.ai';

-- 1. 벤치마크 회원 10명 생성
INSERT INTO users (email, password_hash, name, role, status)
VALUES
    ('bench1@finguard.ai',  '$2a$10$benchmarkDummyHashValue000000000000000000000000000000', '벤치회원1',  'USER', 'ACTIVE'),
    ('bench2@finguard.ai',  '$2a$10$benchmarkDummyHashValue000000000000000000000000000000', '벤치회원2',  'USER', 'ACTIVE'),
    ('bench3@finguard.ai',  '$2a$10$benchmarkDummyHashValue000000000000000000000000000000', '벤치회원3',  'USER', 'ACTIVE'),
    ('bench4@finguard.ai',  '$2a$10$benchmarkDummyHashValue000000000000000000000000000000', '벤치회원4',  'USER', 'ACTIVE'),
    ('bench5@finguard.ai',  '$2a$10$benchmarkDummyHashValue000000000000000000000000000000', '벤치회원5',  'USER', 'ACTIVE'),
    ('bench6@finguard.ai',  '$2a$10$benchmarkDummyHashValue000000000000000000000000000000', '벤치회원6',  'USER', 'ACTIVE'),
    ('bench7@finguard.ai',  '$2a$10$benchmarkDummyHashValue000000000000000000000000000000', '벤치회원7',  'USER', 'ACTIVE'),
    ('bench8@finguard.ai',  '$2a$10$benchmarkDummyHashValue000000000000000000000000000000', '벤치회원8',  'USER', 'ACTIVE'),
    ('bench9@finguard.ai',  '$2a$10$benchmarkDummyHashValue000000000000000000000000000000', '벤치회원9',  'USER', 'ACTIVE'),
    ('bench10@finguard.ai', '$2a$10$benchmarkDummyHashValue000000000000000000000000000000', '벤치회원10', 'USER', 'ACTIVE');

-- 2. 각 회원당 카드사 A/B 2개씩 총 20개 카드 연동 생성
INSERT INTO card_connections (
    user_id, card_company, card_alias, masked_card_number,
    encrypted_card_token, token_fingerprint, status, last_synced_at
)
SELECT
    u.id,
    'CARD_A',
    CONCAT('A카드-', u.id),
    '1234-****-****-5678',
    'enc_bench_dummy_ciphertext_card_a',
    SHA2(CONCAT('BENCH_CARD_A:', u.id), 256),
    'ACTIVE',
    '2026-12-31 23:59:59.000000'
FROM users u
WHERE u.email LIKE 'bench%@finguard.ai';

INSERT INTO card_connections (
    user_id, card_company, card_alias, masked_card_number,
    encrypted_card_token, token_fingerprint, status, last_synced_at
)
SELECT
    u.id,
    'CARD_B',
    CONCAT('B카드-', u.id),
    '5678-****-****-9012',
    'enc_bench_dummy_ciphertext_card_b',
    SHA2(CONCAT('BENCH_CARD_B:', u.id), 256),
    'ACTIVE',
    '2026-12-31 23:59:59.000000'
FROM users u
WHERE u.email LIKE 'bench%@finguard.ai';

-- 3. 20개 카드 x 카드당 25,000건 = 총 500,000건 적재 (회원당 50,000건)
--    cte_max_recursion_depth 기본값(1000)을 초과하지 않도록 500 x 50 = 25,000 조합 사용
INSERT INTO transactions (
    user_id, card_connection_id, external_tx_id, merchant_name,
    category, amount, currency, status, transacted_at
)
WITH RECURSIVE
    d500(n) AS (
        SELECT 0
        UNION ALL
        SELECT n + 1 FROM d500 WHERE n < 499
    ),
    d50(m) AS (
        SELECT 0
        UNION ALL
        SELECT m + 1 FROM d50 WHERE m < 49
    ),
    seq(idx) AS (
        SELECT m * 500 + n FROM d50 CROSS JOIN d500
    )
SELECT
    c.user_id,
    c.id,
    CONCAT('BENCH-', c.id, '-', LPAD(s.idx, 6, '0')),
    ELT(1 + (s.idx % 7), '스타벅스 강남점', '카카오택시', '쿠팡 로켓배송', '한국전력공사', '서울아산약국', 'CGV 용산점', '교보문고 광화문점'),
    ELT(1 + (s.idx % 7), 'FOOD', 'TRANSPORT', 'SHOPPING', 'UTILITY', 'HEALTH', 'ENTERTAINMENT', 'ETC'),
    3000 + ((s.idx * 1750) % 247000),
    'KRW',
    IF(s.idx % 25 = 0, 'CANCELED', 'APPROVED'),
    TIMESTAMPADD(SECOND, (s.idx * 1261) % 31536000, TIMESTAMP('2026-01-01 00:00:00'))
FROM card_connections c
JOIN users u ON u.id = c.user_id
CROSS JOIN seq s
WHERE u.email LIKE 'bench%@finguard.ai';

ANALYZE TABLE users, card_connections, transactions;

SELECT
    COUNT(*) AS total_transactions,
    COUNT(DISTINCT user_id) AS bench_users,
    MIN(transacted_at) AS min_ts,
    MAX(transacted_at) AS max_ts
FROM transactions;
