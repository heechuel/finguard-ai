#!/usr/bin/env python3
"""
FinGuard AI HTTP End-to-End 벤치마크 (Redis Cache-Aside + Offset vs Keyset API)
- 대상: 로컬 실행 중인 core-api (http://localhost:8080) + 50만 건 MySQL + Redis 7
- 측정 항목:
  1. 월별 지출 집계 API (GET /api/v1/transactions/summary/monthly?month=2026-12)
     - Cache Miss (매회 Redis 키 삭제 -> V2 커버링 인덱스 DB 집계 + 캐시 적재)
     - Cache Hit (Redis Cache-Aside 히트, DB 커넥션 점유 0회)
  2. 딥 페이지 거래내역 조회 API
     - Offset API (GET /api/v1/transactions?page=<OFFSET_BENCH_PAGE>&size=20, 기본값 500: DoS 방어 상한 준수)
     - Keyset API (GET /api/v1/transactions/cursor?cursorTransactedAt=...&cursorId=...&size=20)
"""

import json
import math
import os
import subprocess
import time
import urllib.error
import urllib.parse
import urllib.request

BASE_URL = "http://localhost:8080"
BENCH_EMAIL = "bench1@finguard.ai"
BENCH_PASS = "BenchPass123!"
TEMP_EMAIL = "bench_hash_helper@finguard.ai"
# DoS 방어 정책(MAX_OFFSET_PAGE = 500) 준수 기본값. 필요 시 OFFSET_BENCH_PAGE 환경변수로 조정 가능
OFFSET_BENCH_PAGE = int(os.environ.get("OFFSET_BENCH_PAGE", "500"))


def http_json(method: str, path: str, body: dict | None = None, token: str | None = None) -> tuple[int, dict, float]:
    url = BASE_URL + path
    headers = {"Accept": "application/json"}
    data = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(body).encode("utf-8")
    if token:
        headers["Authorization"] = f"Bearer {token}"

    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    t0 = time.perf_counter()
    with urllib.request.urlopen(req, timeout=30) as resp:
        raw = resp.read().decode("utf-8")
        elapsed_ms = (time.perf_counter() - t0) * 1000.0
        return resp.status, json.loads(raw), elapsed_ms


def ensure_bench1_password_and_login() -> tuple[int, str]:
    # 임시 계정으로 유효한 BCrypt 해시 생성 후 bench1@finguard.ai에 복사 (로컬 벤치 전용)
    try:
        http_json("POST", "/api/v1/auth/signup", {
            "email": TEMP_EMAIL,
            "password": BENCH_PASS,
            "name": "벤치해시헬퍼",
        })
    except urllib.error.HTTPError as e:
        if e.code != 409:
            raise

    sql = (
        f"UPDATE users b JOIN users h ON h.email = '{TEMP_EMAIL}' "
        f"SET b.password_hash = h.password_hash WHERE b.email = '{BENCH_EMAIL}'; "
        f"SELECT id FROM users WHERE email = '{BENCH_EMAIL}';"
    )
    out = subprocess.check_output(
        [
            "docker", "exec", "finguard-mysql", "sh", "-c",
            'MYSQL_PWD="$MYSQL_PASSWORD" mysql -N -B -u"$MYSQL_USER" "$MYSQL_DATABASE" -e "$1"',
            "--", sql,
        ],
        text=True,
    ).strip()
    user_id = int(out.splitlines()[-1].strip())

    _, login_resp, _ = http_json("POST", "/api/v1/auth/login", {
        "email": BENCH_EMAIL,
        "password": BENCH_PASS,
    })
    return user_id, login_resp["data"]["accessToken"]


def clear_redis_summary_key(user_id: int, month: str) -> None:
    key = f"finguard:summary:monthly:{user_id}:{month}"
    idx = f"finguard:summary:monthly:keys:{user_id}"
    subprocess.check_call(
        [
            "docker", "exec", "finguard-redis", "sh", "-c",
            'REDISCLI_AUTH="$REDIS_PASSWORD" redis-cli UNLINK "$1" "$2"',
            "--", key, idx,
        ],
        stdout=subprocess.DEVNULL,
    )


def summarize(label: str, samples: list[float]) -> None:
    s = sorted(samples)
    avg = sum(s) / len(s)
    p50 = s[len(s) // 2]
    p95 = s[min(len(s) - 1, math.ceil(len(s) * 0.95) - 1)]
    print(f"- {label}: Avg={avg:.2f}ms, P50={p50:.2f}ms, P95={p95:.2f}ms (min={s[0]:.2f}ms, max={s[-1]:.2f}ms, n={len(s)})")


def main() -> None:
    user_id, token = ensure_bench1_password_and_login()
    print(f"### FinGuard AI HTTP End-to-End Benchmark (user_id={user_id}, 500k rows) ###")

    # Warm-up (JIT/커넥션 풀 워밍업)
    for _ in range(5):
        http_json("GET", "/api/v1/transactions/summary/monthly?month=2026-12", token=token)
        http_json("GET", "/api/v1/transactions/cursor?size=20", token=token)

    # 1-A. 월별 집계 Cache Miss (V2 커버링 인덱스 DB 집계 + Redis 쓰기)
    miss_samples = []
    for _ in range(30):
        clear_redis_summary_key(user_id, "2026-12")
        status, body, ms = http_json("GET", "/api/v1/transactions/summary/monthly?month=2026-12", token=token)
        assert status == 200 and body["success"] is True
        miss_samples.append(ms)

    # 1-B. 월별 집계 Cache Hit (Redis Cache-Aside, DB 커넥션 0회)
    hit_samples = []
    for _ in range(30):
        status, body, ms = http_json("GET", "/api/v1/transactions/summary/monthly?month=2026-12", token=token)
        assert status == 200 and body["success"] is True
        hit_samples.append(ms)

    # 2-A. 딥 페이지 Offset API (DoS 방어 상한 내 최대 페이지 기준)
    offset_samples = []
    for _ in range(15):
        status, body, ms = http_json("GET", f"/api/v1/transactions?page={OFFSET_BENCH_PAGE}&size=20", token=token)
        assert status == 200 and len(body["data"]["items"]) == 20
        offset_samples.append(ms)

    # 2-B. 딥 페이지 Keyset API (40,000번째 행 커서 기준 다음 20건)
    cursor_ts = urllib.parse.quote("2026-03-14T23:23:20Z")
    keyset_samples = []
    for _ in range(30):
        status, body, ms = http_json(
            "GET",
            f"/api/v1/transactions/cursor?cursorTransactedAt={cursor_ts}&cursorId=781&size=20",
            token=token,
        )
        assert status == 200 and len(body["data"]["items"]) == 20
        keyset_samples.append(ms)

    print("\n================ HTTP E2E SUMMARY ================")
    summarize("Monthly Summary API (Cache Miss, V2 Covering Index DB)", miss_samples)
    summarize("Monthly Summary API (Cache Hit, Redis Cache-Aside)", hit_samples)
    summarize(f"Deep-Page List API (Offset page={OFFSET_BENCH_PAGE}, V2)", offset_samples)
    summarize("Deep-Page List API (Keyset cursor row 40,000, V2)", keyset_samples)


if __name__ == "__main__":
    main()
