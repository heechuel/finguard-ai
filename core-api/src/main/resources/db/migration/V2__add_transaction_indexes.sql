-- ============================================================================
-- FinGuard AI 3주차 성능 튜닝 마이그레이션 (V2__add_transaction_indexes.sql)
-- 대상 테이블: transactions (50만 건 Before 실측 기반 복합·커버링 인덱스 적용)
--
-- [적용 근거 (Before 측정 결과)]
--   - V1 상태에서는 fk_transactions_user(user_id) 단일 인덱스만 존재하여
--     회원 1명당 50,000건 랜덤 I/O + 대량 Filesort 발생 (~285~322ms)
--   1. idx_transactions_user_transacted_id:
--      최신 거래 목록 조회 및 Keyset(No-Offset) 커서 페이징에서 Filesort 완전 제거
--   2. idx_transactions_user_status_transacted_cat_amt:
--      월별·기간별 카테고리 지출 집계(GROUP BY category, SUM(amount))를 테이블 접근 없이
--      커버링 인덱스(Using index)만으로 처리
--   3. idx_transactions_user_category_transacted_id:
--      카테고리 + 기간 필터 거래내역 최신순 조회 시 Sort 제거 및 Range Scan 최적화
-- ============================================================================

CREATE INDEX idx_transactions_user_transacted_id
    ON transactions (user_id, transacted_at DESC, id DESC);

CREATE INDEX idx_transactions_user_status_transacted_cat_amt
    ON transactions (user_id, status, transacted_at, category, amount);

CREATE INDEX idx_transactions_user_category_transacted_id
    ON transactions (user_id, category, transacted_at DESC, id DESC);
