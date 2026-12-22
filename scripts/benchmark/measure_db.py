#!/usr/bin/env python3
"""
FinGuard AI DB 성능 Before/After 정밀 실측 스크립트.
로컬 Docker MySQL 8.0(finguard-mysql)에서 동일 쿼리(Q1~Q4 + Keyset)의
EXPLAIN ANALYZE 결과 및 워밍업 후 반복 실행 시간(Avg / P50 / P95 ms)을 측정한다.
"""

import statistics
import subprocess
import sys
import time


def run_mysql(sql: str) -> str:
    cmd = [
        "docker", "exec", "finguard-mysql", "sh", "-c",
        'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" "$MYSQL_DATABASE" -N -B -e "$1"',
        "--", sql
    ]
    res = subprocess.run(cmd, capture_output=True, text=True, check=True)
    return res.stdout.strip()


def run_mysql_raw(sql: str) -> str:
    cmd = [
        "docker", "exec", "finguard-mysql", "sh", "-c",
        'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u"$MYSQL_USER" "$MYSQL_DATABASE" -e "$1"',
        "--", sql
    ]
    res = subprocess.run(cmd, capture_output=True, text=True, check=True)
    return res.stdout.strip()


def measure_query(name: str, sql: str, warmup: int = 3, iterations: int = 15) -> dict:
    # 워밍업 (InnoDB 버퍼 풀 편향 제거 및 안정화)
    for _ in range(warmup):
        run_mysql(sql)

    explain_out = run_mysql_raw("EXPLAIN ANALYZE " + sql)

    timings_ms = []
    for _ in range(iterations):
        # 서버 실행 시간 정밀 측정 (MySQL SQL 내부 타이머 + 클라이언트 왕복 제외를 위해 PROFILING 대신
        # EXPLAIN ANALYZE의 actual time 및 다중 실행 서버 측정 병행)
        start = time.perf_counter()
        # 단일 세션에서 5회 실행 후 /5로 프로세스 기동 오버헤드 제거
        batch_sql = f"""
        SET @t0 = NOW(6);
        DO (SELECT COUNT(*) FROM ({sql.rstrip(';')}) AS sub1);
        DO (SELECT COUNT(*) FROM ({sql.rstrip(';')}) AS sub2);
        DO (SELECT COUNT(*) FROM ({sql.rstrip(';')}) AS sub3);
        SELECT TIMESTAMPDIFF(MICROSECOND, @t0, NOW(6)) / 3000.0;
        """
        out = run_mysql(batch_sql)
        _ = time.perf_counter() - start
        timings_ms.append(float(out.splitlines()[-1]))

    timings_ms.sort()
    avg_ms = statistics.mean(timings_ms)
    p50_ms = statistics.median(timings_ms)
    p95_idx = min(len(timings_ms) - 1, int(len(timings_ms) * 0.95))
    p95_ms = timings_ms[p95_idx]

    print(f"\n==================== {name} ====================")
    print(f"Avg: {avg_ms:.2f} ms | P50: {p50_ms:.2f} ms | P95: {p95_ms:.2f} ms (n={iterations}x3)")
    print(explain_out)
    return {"name": name, "avg": avg_ms, "p50": p50_ms, "p95": p95_ms}


def main():
    label = sys.argv[1] if len(sys.argv) > 1 else "BENCHMARK"
    print(f"### FinGuard AI DB Benchmark [{label}] ###")

    user_id = run_mysql("SELECT id FROM users WHERE email = 'bench1@finguard.ai' LIMIT 1;")
    total_cnt = run_mysql("SELECT COUNT(*) FROM transactions;")
    user_cnt = run_mysql(f"SELECT COUNT(*) FROM transactions WHERE user_id = {user_id};")
    print(f"Target user_id={user_id} | total_rows={total_cnt} | user_rows={user_cnt}")

    # OFFSET 40000 직전(40000번째) 행의 커서 값 추출
    cursor_row = run_mysql(f"""
        SELECT transacted_at, id
        FROM transactions
        WHERE user_id = {user_id}
        ORDER BY transacted_at DESC, id DESC
        LIMIT 1 OFFSET 39999;
    """)
    cursor_ts, cursor_id = cursor_row.split("\t")
    print(f"Deep-page cursor (at row 40,000): transacted_at='{cursor_ts}', id={cursor_id}")

    queries = [
        (
            "Q1: 최신 거래 목록 1페이지 (LIMIT 20 OFFSET 0)",
            f"""
            SELECT t.id, c.id AS card_id, c.card_company, c.card_alias, t.external_tx_id,
                   t.merchant_name, t.category, t.amount, t.currency, t.status, t.transacted_at
            FROM transactions t
            JOIN card_connections c ON c.id = t.card_connection_id
            WHERE t.user_id = {user_id}
            ORDER BY t.transacted_at DESC, t.id DESC
            LIMIT 20 OFFSET 0
            """
        ),
        (
            "Q2-Offset: 딥 페이지 Offset 페이징 (LIMIT 20 OFFSET 40000)",
            f"""
            SELECT t.id, c.id AS card_id, c.card_company, c.card_alias, t.external_tx_id,
                   t.merchant_name, t.category, t.amount, t.currency, t.status, t.transacted_at
            FROM transactions t
            JOIN card_connections c ON c.id = t.card_connection_id
            WHERE t.user_id = {user_id}
            ORDER BY t.transacted_at DESC, t.id DESC
            LIMIT 20 OFFSET 40000
            """
        ),
        (
            "Q2-Keyset: 딥 페이지 Keyset(No-Offset) 커서 페이징 (row 40,001~40,020)",
            f"""
            SELECT t.id, c.id AS card_id, c.card_company, c.card_alias, t.external_tx_id,
                   t.merchant_name, t.category, t.amount, t.currency, t.status, t.transacted_at
            FROM transactions t
            JOIN card_connections c ON c.id = t.card_connection_id
            WHERE t.user_id = {user_id}
              AND t.transacted_at <= '{cursor_ts}'
              AND (t.transacted_at < '{cursor_ts}' OR t.id < {cursor_id})
            ORDER BY t.transacted_at DESC, t.id DESC
            LIMIT 20
            """
        ),
        (
            "Q3: 월별 카테고리별 승인 지출 집계 (GROUP BY category, 2026-12)",
            f"""
            SELECT t.category, SUM(t.amount) AS total_amount, COUNT(t.id) AS tx_count
            FROM transactions t
            WHERE t.user_id = {user_id}
              AND t.status = 'APPROVED'
              AND t.transacted_at >= '2026-12-01 00:00:00'
              AND t.transacted_at < '2027-01-01 00:00:00'
            GROUP BY t.category
            ORDER BY total_amount DESC
            """
        ),
        (
            "Q4: 기간+카테고리 필터 목록 조회 (FOOD, 3개월, LIMIT 20)",
            f"""
            SELECT t.id, c.id AS card_id, c.card_company, c.card_alias, t.external_tx_id,
                   t.merchant_name, t.category, t.amount, t.currency, t.status, t.transacted_at
            FROM transactions t
            JOIN card_connections c ON c.id = t.card_connection_id
            WHERE t.user_id = {user_id}
              AND t.category = 'FOOD'
              AND t.transacted_at >= '2026-10-01 00:00:00'
              AND t.transacted_at < '2027-01-01 00:00:00'
            ORDER BY t.transacted_at DESC, t.id DESC
            LIMIT 20 OFFSET 0
            """
        ),
    ]

    results = []
    for name, sql in queries:
        results.append(measure_query(name, sql))

    print("\n================ SUMMARY ================")
    for r in results:
        print(f"- {r['name']}: Avg={r['avg']:.2f}ms, P50={r['p50']:.2f}ms, P95={r['p95']:.2f}ms")


if __name__ == "__main__":
    main()
