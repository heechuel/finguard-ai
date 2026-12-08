package com.finguard.coreapi.global.security;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Redis 기반 Access JWT 즉시 폐기 저장소.
 *
 * <p>보안 설계:
 * <ul>
 *   <li>개별 토큰 {@code jti} 블랙리스트(남은 만료 시간만큼 TTL 유지)와 사용자 단위 무효화 기준 시각({@code revokedBeforeMs})을 병행 관리한다.</li>
 *   <li>인증 경계이므로 캐시와 달리 Redis 장애 시 Fail-Open 하지 않고 예외를 전파해 Fail-Closed로 차단한다.</li>
 *   <li>단일 {@code MGET}으로 {@code jti} 및 사용자 무효화 키를 1회 네트워크 왕복으로 검증한다.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class AccessTokenRevocationStore {

    private static final String REVOKED_JTI_PREFIX = "finguard:auth:revoked:jti:";
    private static final String REVOKED_USER_PREFIX = "finguard:auth:revoked:user:";
    private static final long CLOCK_SKEW_BUFFER_MS = 60_000L;

    /**
     * 사용자별 무효화 기준 시각을 단조 증가(MAX)로 갱신하는 Lua 스크립트.
     * 동시 로그아웃/비활성화 요청이 더 이른 시각으로 덮어쓰는 것을 방지한다.
     */
    private static final DefaultRedisScript<Long> MONOTONIC_REVOKE_USER_SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('GET', KEYS[1])
            local incoming = tonumber(ARGV[1])
            local ttlMs = tonumber(ARGV[2])
            if (not current) or (tonumber(current) < incoming) then
                redis.call('SET', KEYS[1], tostring(incoming), 'PX', ttlMs)
                return incoming
            else
                redis.call('PEXPIRE', KEYS[1], ttlMs)
                return tonumber(current)
            end
            """,
            Long.class
    );

    private final StringRedisTemplate redisTemplate;

    /**
     * 특정 Access JWT의 {@code jti}를 남은 만료 시간 동안 폐기 목록에 등록한다.
     */
    public void revokeToken(String jti, Instant expiresAt) {
        if (jti == null || jti.isBlank() || expiresAt == null) {
            return;
        }
        long remainingMs = Duration.between(Instant.now(), expiresAt).toMillis();
        if (remainingMs <= 0L) {
            return;
        }
        redisTemplate.opsForValue().set(jtiKey(jti), "1", Duration.ofMillis(remainingMs));
    }

    /**
     * 특정 사용자의 지정 시각({@code revokedBeforeMs}) 이하에 발급된 모든 Access JWT를 일괄 무효화한다.
     */
    public void revokeAllForUser(Long userId, long revokedBeforeMs, long accessTokenTtlMs) {
        long ttlMs = Math.max(1_000L, accessTokenTtlMs + CLOCK_SKEW_BUFFER_MS);
        redisTemplate.execute(
                MONOTONIC_REVOKE_USER_SCRIPT,
                List.of(userKey(userId)),
                String.valueOf(revokedBeforeMs),
                String.valueOf(ttlMs)
        );
    }

    /**
     * 로그아웃 직후 동일 밀리초에 재로그인하더라도 새로 발급된 Access JWT가 직전 {@code revokedBeforeMs}에
     * 의해 오탐 차단되지 않도록 단조 증가 발급 시각(ms)을 계산한다.
     */
    public long nextValidIssuedAtMs(Long userId) {
        long nowMs = System.currentTimeMillis();
        String revokedBeforeRaw = redisTemplate.opsForValue().get(userKey(userId));
        if (revokedBeforeRaw == null || revokedBeforeRaw.isBlank()) {
            return nowMs;
        }
        try {
            long revokedBeforeMs = Long.parseLong(revokedBeforeRaw);
            return Math.max(nowMs, revokedBeforeMs + 1L);
        } catch (NumberFormatException ex) {
            return nowMs;
        }
    }

    /**
     * 해당 Access JWT가 개별 폐기({@code jti}) 또는 사용자 일괄 무효화({@code issuedAtMs <= revokedBeforeMs}) 대상인지 확인한다.
     */
    public boolean isRevoked(String jti, Long userId, long issuedAtMs) {
        List<String> values = redisTemplate.opsForValue().multiGet(List.of(jtiKey(jti), userKey(userId)));
        if (values == null || values.size() < 2) {
            return false;
        }
        if (values.get(0) != null) {
            return true;
        }
        String revokedBeforeRaw = values.get(1);
        if (revokedBeforeRaw != null && !revokedBeforeRaw.isBlank()) {
            try {
                long revokedBeforeMs = Long.parseLong(revokedBeforeRaw);
                return issuedAtMs <= revokedBeforeMs;
            } catch (NumberFormatException ex) {
                // 손상된 무효화 레코드 발견 시 안전 측(Fail-Closed)으로 차단
                return true;
            }
        }
        return false;
    }

    private static String jtiKey(String jti) {
        return REVOKED_JTI_PREFIX + jti;
    }

    private static String userKey(Long userId) {
        return REVOKED_USER_PREFIX + userId;
    }
}
