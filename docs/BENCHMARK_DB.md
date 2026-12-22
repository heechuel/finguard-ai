# FinGuard AI — DB 조회·집계 성능 튜닝 벤치마크 리포트 (50만 건 실측)

> **실험 목적**: 50만 건 거래내역(`transactions`) 환경에서 무인덱스 상태(`V1`)의 병목을 `EXPLAIN ANALYZE`로 정량 진단하고, Flyway `V2` 복합·커버링 인덱스 + Keyset(No-Offset) 커서 페이징 + 월별 지출 집계 Redis Cache-Aside 적용 전/후 성능을 실측 비교한다.

---

## 1. 실험 환경 및 데이터셋

| 항목 | 구성 |
|---|---|
| **DBMS** | MySQL 8.0 (InnoDB, Docker `finguard-mysql`, UTC, `utf8mb4_0900_ai_ci`) |
| **Cache** | Redis 7 Alpine (Docker `finguard-redis`) |
| **Application** | Java 21, Spring Boot 3.4.3 (`core-api`, QueryDSL 5.1.0) |
| **데이터셋 규모** | 회원 10명 × 카드 2개 × 회원당 50,000건 = **총 500,000건** (`scripts/benchmark/seed_500k.sql`) |
| **데이터 분포** | 2026년 12개월 균등 분산, `APPROVED` 96% / `CANCELED` 4%, 7개 카테고리(`FOOD`, `TRANSPORT`, `SHOPPING`, `UTILITIES`, `HEALTH`, `ENTERTAINMENT`, `ETC`) |
| **측정 대상** | `user_id = 1` (`bench1@finguard.ai`, 보유 거래 50,000건, 2026-12 승인 거래 4,062건) |
| **측정 방식** | SQL: MySQL 서버 내부 `NOW(6)` 마이크로초 타이밍(`n=15×3`, 워밍업 포함) + `EXPLAIN ANALYZE` (`scripts/benchmark/measure_db.py`)<br>HTTP E2E: 로컬 `core-api` REST API 왕복 측정(`n=15~30`, `scripts/benchmark/measure_cache.py`) |

---

## 2. 적용한 최적화 전략

### 2.1 Flyway `V2__add_transaction_indexes.sql` (복합·커버링 인덱스 3종)

| 인덱스명 | 컬럼 구성 | 적용 대상 및 설계 근거 |
|---|---|---|
| `idx_transactions_user_transacted_id` | `(user_id, transacted_at DESC, id DESC)` | 기본 최신순 거래 목록 및 Keyset 커서 페이징에서 `Filesort` 완전 제거, `LIMIT 20` 조기 종료 |
| `idx_transactions_user_status_transacted_cat_amt` | `(user_id, status, transacted_at, category, amount)` | 월별·기간별 승인 지출 집계(`GROUP BY category, SUM(amount)`)를 테이블 힙 랜덤 I/O 없이 **Covering Index**만으로 처리 |
| `idx_transactions_user_category_transacted_id` | `(user_id, category, transacted_at DESC, id DESC)` | 카테고리 + 기간 필터 최신순 목록 조회에서 `Sort` 제거 및 `Range Scan` 최적화 |

### 2.2 Keyset (No-Offset) 커서 페이징 (`GET /api/v1/transactions/cursor`)
- **문제**: Offset 페이징은 복합 인덱스가 있어도 `OFFSET 40000`에 도달하기 위해 앞선 40,000건을 읽고 조인한 뒤 버리는 선형 비용(`O(offset + size)`) + 별도 `COUNT(*)` 비용이 발생한다.
- **해결**: 복합 커서 `(transacted_at, id)` 기반으로 `transacted_at <= :cursorTs AND (transacted_at < :cursorTs OR id < :cursorId)` 조건을 적용해 MySQL 옵티마이저가 `idx_transactions_user_transacted_id`의 Range Scan 시작점으로 즉시 점프하도록 설계했다. 또한 `LIMIT size + 1` 조회로 `hasNext`를 판별해 `COUNT(*)` 쿼리를 제거했다.

### 2.3 월별 지출 집계 Redis Cache-Aside (`MonthlySummaryCacheService`)
- **문제**: 대시보드 진입 시 반복 호출되는 월별 집계 API는 2개의 DB 집계 쿼리(상태별 + 카테고리별)와 HikariCP 커넥션을 매번 점유한다.
- **해결**: `TransactionQueryService.getMonthlySummary()`에서 클래스/메서드 레벨 `@Transactional`을 제거해 **Redis Cache Hit 시 DB 커넥션을 0회 점유**하도록 설계했다.
- **운영 안전장치**:
  - Redis 장애 시 DB 조회로 자동 폴백(**Fail-Open**).
  - `KEYS *` 블로킹 명령 대신 사용자별 캐시 키 Set(`finguard:summary:monthly:keys:{userId}`)을 관리하고, 거래내역 증분 동기화 완료 시 **`UNLINK` 비블로킹 삭제**로 캐시 정합성을 유지한다.

---

## 3. SQL 레벨 Before vs After 실측 결과 (500,000건)

| 쿼리 시나리오 | Before (`V1`, 무인덱스)<br>Avg / P50 / P95 | After (`V2`, 인덱스 적용)<br>Avg / P50 / P95 | 평균 응답 단축률 (배수) | 핵심 실행 계획 변화 |
|---|---:|---:|---:|---|
| **Q1. 최신 거래 1페이지**<br>(`LIMIT 20 OFFSET 0`) | 302.65 ms<br>297.84 / 345.76 ms | **0.38 ms**<br>0.36 / 0.71 ms | **99.87% 단축**<br>(**796배** 개선) | 50,000건 스캔 + `Filesort`<br>→ `Index range scan` 20건 즉시 종료 |
| **Q2-Offset. 딥 페이지 Offset**<br>(`LIMIT 20 OFFSET 40000`) | 322.59 ms<br>319.02 / 363.07 ms | **98.25 ms**<br>97.25 / 104.29 ms | 69.54% 단축<br>(3.3배 개선) | 인덱스 적용 후에도 `OFFSET 40000`으로 40,020건 정렬·조인·스킵 불가피 |
| **Q2-Keyset. 딥 페이지 Keyset**<br>(`row 40,001~40,020`, No-Offset) | 276.60 ms (V1)<br>271.05 / 319.94 ms | **0.31 ms**<br>0.30 / 0.39 ms | **99.90% 단축**<br>(V1 Offset 대비 **1,041배**, V2 Offset 대비 **317배**) | `idx_transactions_user_transacted_id` Range Scan으로 20건만 읽고 종료 |
| **Q3. 월별 카테고리별 지출 집계**<br>(`GROUP BY category`, 2026-12) | 290.39 ms<br>284.26 / 337.97 ms | **3.47 ms**<br>3.45 / 3.74 ms | **98.81% 단축**<br>(**83.7배** 개선) | 50,000건 테이블 랜덤 I/O<br>→ **`Covering index range scan`** 4,062건 (테이블 접근 0회) |
| **Q4. 기간+카테고리 필터 목록**<br>(`FOOD`, 3개월, `LIMIT 20`) | 285.60 ms<br>285.09 / 292.52 ms | **0.31 ms**<br>0.30 / 0.35 ms | **99.89% 단축**<br>(**921배** 개선) | 50,000건 스캔 + 1,798건 필터 + `Sort`<br>→ `Index range scan` 20건 즉시 종료 |

---

## 4. HTTP End-to-End 실측 결과 (Redis Cache-Aside & Keyset API)

`core-api`(8080) + 50만 건 MySQL + Redis 7 환경에서 실제 JWT 인증 요청 왕복 시간 측정 결과:

| API 시나리오 | Avg | P50 | P95 | 개선 효과 |
|---|---:|---:|---:|---|
| **월별 지출 집계 API — Cache Miss**<br>(`GET /api/v1/transactions/summary/monthly?month=2026-12`, V2 Covering Index DB) | 22.13 ms | 21.71 ms | 24.25 ms | V2 커버링 인덱스 기반 2개 집계 쿼리 + Redis 적재 |
| **월별 지출 집계 API — Cache Hit**<br>(`Redis Cache-Aside`, DB 커넥션 점유 0회) | **3.69 ms** | **3.72 ms** | **4.31 ms** | **Avg 83.3% 단축 (6.0배)**, P95 **82.2% 단축** + DB 커넥션 풀 부하 0 |
| **딥 페이지 거래내역 조회 — Offset API**<br>(`GET /api/v1/transactions?page=2000&size=20`, V2) | 117.00 ms | 110.42 ms | 178.71 ms | `COUNT(*)` + `OFFSET 40000` 스킵 비용 발생 *(벤치마크 이후 DoS 방어를 위해 Offset `page <= 500` 상한 적용, 딥 페이지는 `/cursor` 사용)* |
| **딥 페이지 거래내역 조회 — Keyset API**<br>(`GET /api/v1/transactions/cursor?...&size=20`, V2) | **14.11 ms** *(단발 GC 1회 포함)* | **8.16 ms** | **12.46 ms** | **P50 92.6% 단축 (13.5배)**, **P95 93.0% 단축 (14.3배)** |

---

## 5. 핵심 `EXPLAIN ANALYZE` 비교 발췌

### 5.1 Q2 딥 페이지: Offset vs Keyset (`V2` 적용 후)

**After — Offset (`LIMIT 20 OFFSET 40000`, `98.25ms`)**:
```text
-> Limit/Offset: 20/40000 row(s)  (actual time=103..103 rows=20 loops=1)
    -> Nested loop inner join  (actual time=75.2..102 rows=40020 loops=1)
        -> Sort: t.transacted_at DESC, t.id DESC  (actual time=75.2..78.9 rows=40020 loops=1)
            -> Index lookup on t using idx_transactions_user_category_transacted_id (user_id=1)  (actual time=0.205..61.1 rows=50000 loops=1)
        -> Single-row index lookup on c using PRIMARY (id=t.card_connection_id)  (actual time=0.000461..0.000481 rows=1 loops=40020)
```
> 인덱스가 있어도 `OFFSET 40000` 때문에 40,020건 정렬 및 `card_connections` 40,020회 Nested Loop Join을 수행한 뒤 앞 40,000건을 폐기한다.

**After — Keyset (`row 40,001~40,020`, `0.31ms`)**:
```text
-> Limit: 20 row(s)  (actual time=0.226..0.242 rows=20 loops=1)
    -> Nested loop inner join  (actual time=0.225..0.24 rows=20 loops=1)
        -> Index range scan on t using idx_transactions_user_transacted_id over (user_id = 1 AND '2026-03-14 23:23:20.000000' <= transacted_at),
           with index condition: ((t.user_id = 1) and (t.transacted_at <= TIMESTAMP'2026-03-14 23:23:20')
                                  and ((t.transacted_at < TIMESTAMP'2026-03-14 23:23:20') or (t.id < 781)))
           (actual time=0.22..0.223 rows=20 loops=1)
        -> Single-row index lookup on c using PRIMARY (id=t.card_connection_id)  (actual time=0.000715..0.000740 rows=1 loops=20)
```
> `Sort`가 완전히 사라지고 `Index range scan`으로 정확히 20건만 읽으며 `card_connections` 조인도 `loops=20`으로 축소되었다.

### 5.2 Q3 월별 카테고리별 승인 지출 집계 (`2026-12`)

**Before (`V1`, `290.39ms`)**:
- `fk_transactions_user`로 회원 전체 50,000건 테이블 힙 랜덤 I/O 수행 후 4,062건 필터링 + 집계.

**After (`V2`, `3.47ms`)**:
```text
-> Sort: total_amount DESC  (actual time=2.89..2.89 rows=7 loops=1)
    -> Table scan on <temporary>  (actual time=2.87..2.87 rows=7 loops=1)
        -> Aggregate using temporary table  (actual time=2.87..2.87 rows=7 loops=1)
            -> Filter: ((t.`status` = 'APPROVED') and (t.user_id = 1)
                        and (t.transacted_at >= TIMESTAMP'2026-12-01 00:00:00')
                        and (t.transacted_at < TIMESTAMP'2027-01-01 00:00:00'))  (actual time=0.0425..1.62 rows=4062 loops=1)
                -> Covering index range scan on t using idx_transactions_user_status_transacted_cat_amt
                   over (user_id = 1 AND status = 'APPROVED'
                         AND '2026-12-01 00:00:00.000000' <= transacted_at < '2027-01-01 00:00:00.000000')
                   (actual time=0.0398..1.02 rows=4062 loops=1)
```
> `Covering index range scan`만으로 `category`와 `amount`까지 획득하여 테이블 힙 접근 없이 1.02ms 만에 4,062건을 스캔했다.

---

## 6. 재현 방법

```bash
# 1. 50만 건 시드 적재 (로컬 Docker MySQL)
docker exec -i finguard-mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" "$MYSQL_DATABASE"' < scripts/benchmark/seed_500k.sql

# 2. SQL 벤치마크 실행 (V2 마이그레이션 전/후)
python3 scripts/benchmark/measure_db.py "AFTER_V2_INDEXES"

# 3. HTTP E2E Redis 캐시 & Keyset 벤치마크 실행 (core-api 기동 상태)
python3 scripts/benchmark/measure_cache.py
```
