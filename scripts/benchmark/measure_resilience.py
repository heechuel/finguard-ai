#!/usr/bin/env python3
"""
FinGuard AI 3주차 외부 카드사 장애·지연 격리 벤치마크 (Resilience4j Before vs After)
- 대상: core-api (http://localhost:8080) + mock-card-server (http://localhost:8081)
- 시나리오:
  1. 카드사 A 지연 장애(delayMs=3500ms) 하에 동시 10스레드 x 총 20건 동기화 요청
  2. 카드사 A 연속 503 장애(delayMs=800ms, forceStatusCode=503) 하에 15건 순차 동기화 요청
  3. 카드사 A 장애 상태에서 카드사 B 정상 동기화 10건(카드사별 장애 격리 검증)
"""

import concurrent.futures
import json
import math
import sys
import time
import urllib.error
import urllib.request
from collections import Counter

CORE_URL = "http://localhost:8080"
MOCK_URL = "http://localhost:8081"
USER_EMAIL = "resilience_bench@finguard.ai"
USER_PASS = "ResilPass123!"
TOKEN_A = "resil-bench-card-a-token"
TOKEN_B = "resil-bench-card-b-token"


def http_req(base: str, method: str, path: str, body: dict | None = None, token: str | None = None) -> tuple[int, str, float]:
    url = base + path
    headers = {"Accept": "application/json"}
    data = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(body).encode("utf-8")
    if token:
        headers["Authorization"] = f"Bearer {token}"

    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    t0 = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, raw, (time.perf_counter() - t0) * 1000.0
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        return e.code, raw, (time.perf_counter() - t0) * 1000.0


def set_fault(company: str, delay_ms: int, failure_rate: float, force_status: int | None) -> None:
    status, body, _ = http_req(
        MOCK_URL,
        "PUT",
        f"/mock/admin/faults/{company}",
        {"delayMs": delay_ms, "failureRate": failure_rate, "forceStatusCode": force_status},
    )
    assert status == 200, f"Fault update failed: {status} {body}"


def reset_faults() -> None:
    status, _, _ = http_req(MOCK_URL, "DELETE", "/mock/admin/faults")
    assert status == 204


def setup_environment() -> tuple[str, int, int]:
    reset_faults()
    # 1. Mock 카드사 A/B 테스트 카드 등록 (이미 있으면 덮어쓰기)
    for company, token, name, masked in [
        ("CARD_A", TOKEN_A, "벤치 A카드", "1111-****-****-1111"),
        ("CARD_B", TOKEN_B, "벤치 B카드", "2222-****-****-2222"),
    ]:
        status, body, _ = http_req(
            MOCK_URL,
            "POST",
            "/mock/admin/cards",
            {
                "cardCompany": company,
                "cardToken": token,
                "cardName": name,
                "maskedCardNumber": masked,
                "seedCount": 5,
            },
        )
        assert status in (200, 201), f"Mock card create failed: {status} {body}"

    # 2. core-api 사용자 회원가입(409 무시) 및 로그인
    http_req(CORE_URL, "POST", "/api/v1/auth/signup", {
        "email": USER_EMAIL,
        "password": USER_PASS,
        "name": "장애벤치유저",
    })
    status, body, _ = http_req(CORE_URL, "POST", "/api/v1/auth/login", {
        "email": USER_EMAIL,
        "password": USER_PASS,
    })
    assert status == 200, f"Login failed: {status} {body}"
    jwt = json.loads(body)["data"]["accessToken"]

    # 3. 카드 A, B 연동 (이미 연동되어 있으면 목록에서 ID 조회)
    for company, token, alias in [
        ("CARD_A", TOKEN_A, "장애벤치 A카드"),
        ("CARD_B", TOKEN_B, "장애벤치 B카드"),
    ]:
        http_req(
            CORE_URL,
            "POST",
            "/api/v1/cards/connections",
            {"cardCompany": company, "cardToken": token, "cardAlias": alias},
            token=jwt,
        )

    status, body, _ = http_req(CORE_URL, "GET", "/api/v1/cards/connections", token=jwt)
    assert status == 200, f"Get connections failed: {status} {body}"
    cards = json.loads(body)["data"]
    card_a_id = next(c["connectionId"] for c in cards if c["cardCompany"] == "CARD_A")
    card_b_id = next(c["connectionId"] for c in cards if c["cardCompany"] == "CARD_B")

    # 정상 워밍업 2회 (이전 테스트로 HALF_OPEN 상태인 경우 CLOSED로 완전 자가 복구)
    for _ in range(2):
        http_req(CORE_URL, "POST", f"/api/v1/cards/connections/{card_a_id}/sync", token=jwt)
        http_req(CORE_URL, "POST", f"/api/v1/cards/connections/{card_b_id}/sync", token=jwt)
    return jwt, card_a_id, card_b_id


def parse_error_code(raw: str) -> str:
    try:
        parsed = json.loads(raw)
        if parsed.get("success") is True:
            return "OK"
        return parsed.get("error", {}).get("code", "UNKNOWN")
    except Exception:
        return "NON_JSON"


def print_stats(title: str, results: list[tuple[int, str, float]], wall_ms: float) -> None:
    latencies = sorted(r[2] for r in results)
    avg = sum(latencies) / len(latencies)
    p50 = latencies[len(latencies) // 2]
    p95 = latencies[min(len(latencies) - 1, math.ceil(len(latencies) * 0.95) - 1)]
    codes = Counter(f"{r[0]}:{parse_error_code(r[1])}" for r in results)
    print(f"\n==================== {title} ====================")
    print(f"Total requests: {len(results)} | Wall-clock: {wall_ms:.1f} ms")
    print(f"Latency -> Avg: {avg:.2f} ms | P50: {p50:.2f} ms | P95: {p95:.2f} ms | Min: {latencies[0]:.2f} ms | Max: {latencies[-1]:.2f} ms")
    print(f"Status/Code breakdown: {dict(codes)}")


def main() -> None:
    label = sys.argv[1] if len(sys.argv) > 1 else "RUN"
    mode = sys.argv[2] if len(sys.argv) > 2 else "all"
    print(f"### FinGuard AI Resilience Benchmark [{label}] (mode={mode}) ###")
    jwt, card_a_id, card_b_id = setup_environment()

    if mode in ("all", "s1"):
        # 시나리오 1: 카드사 A 연속 503 장애 (delay=800ms, forceStatus=503) — 15건 순차 호출
        set_fault("CARD_A", delay_ms=800, failure_rate=0.0, force_status=503)
        t0 = time.perf_counter()
        s1_results = []
        for _ in range(15):
            s1_results.append(http_req(CORE_URL, "POST", f"/api/v1/cards/connections/{card_a_id}/sync", token=jwt))
        s1_wall = (time.perf_counter() - t0) * 1000.0
        print_stats("S1: CARD_A 연속 503 장애 (delay=800ms, 15건 순차)", s1_results, s1_wall)

        # 시나리오 3: 카드사 A 장애(서킷 OPEN) 상태에서 카드사 B 정상 동기화 10건 (장애 격리 확인)
        t0 = time.perf_counter()
        s3_results = []
        for _ in range(10):
            s3_results.append(http_req(CORE_URL, "POST", f"/api/v1/cards/connections/{card_b_id}/sync", token=jwt))
        s3_wall = (time.perf_counter() - t0) * 1000.0
        print_stats("S3: CARD_A 장애 중 CARD_B 정상 동기화 (10건, 장애 격리)", s3_results, s3_wall)

    if mode in ("all", "s2"):
        # 시나리오 2: 카드사 A 심각 지연 장애 (delay=3500ms) — 동시 10스레드 x 총 20건
        set_fault("CARD_A", delay_ms=3500, failure_rate=0.0, force_status=None)
        t0 = time.perf_counter()
        with concurrent.futures.ThreadPoolExecutor(max_workers=10) as pool:
            futures = [
                pool.submit(http_req, CORE_URL, "POST", f"/api/v1/cards/connections/{card_a_id}/sync", None, jwt)
                for _ in range(20)
            ]
            s2_results = [f.result() for f in futures]
        s2_wall = (time.perf_counter() - t0) * 1000.0
        print_stats("S2: CARD_A 3.5초 지연 장애 (동시 10스레드 x 총 20건)", s2_results, s2_wall)

    reset_faults()


if __name__ == "__main__":
    main()
