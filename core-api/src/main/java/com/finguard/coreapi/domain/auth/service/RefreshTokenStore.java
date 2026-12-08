package com.finguard.coreapi.domain.auth.service;

import com.finguard.coreapi.global.crypto.AesCryptoService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Redis 기반 Refresh Token 저장소.
 * Redis 유출 시에도 토큰 평문이 노출되지 않도록 HMAC-SHA256 지문만 저장하며,
 * 회전(Rotation) 시 Redis Lua CAS로 원자적 비교-교체를 수행해 동시 재발급 경합 및 로그아웃 세션 부활을 차단한다.
 */
@Component
@RequiredArgsConstructor
public class RefreshTokenStore {

    private static final String KEY_PREFIX = "finguard:refresh:";

    /**
     * 키가 존재하고 저장된 지문이 기존 토큰 지문과 정확히 일치할 때만 새 지문과 TTL로 원자적 교체한다.
     * 반환값: 1(교체 성공), 0(키 없음/로그아웃·만료), -1(지문 불일치/이미 회전됨).
     */
    private static final DefaultRedisScript<Long> ATOMIC_ROTATE_SCRIPT = new DefaultRedisScript<>(
            """
            local current = redis.call('GET', KEYS[1])
            if not current then
                return 0
            end
            if current ~= ARGV[1] then
                return -1
            end
            redis.call('SET', KEYS[1], ARGV[2], 'PX', tonumber(ARGV[3]))
            return 1
            """,
            Long.class
    );

    private final StringRedisTemplate redisTemplate;
    private final AesCryptoService aesCryptoService;

    public void save(Long userId, String refreshToken, long ttlMs) {
        String fingerprint = aesCryptoService.fingerprint(refreshToken);
        redisTemplate.opsForValue().set(key(userId), fingerprint, Duration.ofMillis(ttlMs));
    }

    /**
     * 현재 저장된 Refresh Token 지문이 {@code expectedCurrentToken}과 일치하는 경우에만
     * {@code newRefreshToken} 지문으로 원자적 교체(Lua CAS)한다.
     */
    public RotationResult rotateIfMatches(
            Long userId,
            String expectedCurrentToken,
            String newRefreshToken,
            long ttlMs
    ) {
        String expectedFingerprint = aesCryptoService.fingerprint(expectedCurrentToken);
        String newFingerprint = aesCryptoService.fingerprint(newRefreshToken);
        Long result = redisTemplate.execute(
                ATOMIC_ROTATE_SCRIPT,
                List.of(key(userId)),
                expectedFingerprint,
                newFingerprint,
                String.valueOf(ttlMs)
        );
        if (result == null || result == 0L) {
            return RotationResult.MISSING;
        }
        return result == 1L ? RotationResult.ROTATED : RotationResult.MISMATCH;
    }

    public boolean matches(Long userId, String refreshToken) {
        String storedFingerprint = redisTemplate.opsForValue().get(key(userId));
        if (storedFingerprint == null) {
            return false;
        }
        String candidateFingerprint = aesCryptoService.fingerprint(refreshToken);
        return MessageDigest.isEqual(
                storedFingerprint.getBytes(StandardCharsets.UTF_8),
                candidateFingerprint.getBytes(StandardCharsets.UTF_8)
        );
    }

    public void delete(Long userId) {
        redisTemplate.delete(key(userId));
    }

    private static String key(Long userId) {
        return KEY_PREFIX + userId;
    }

    public enum RotationResult {
        ROTATED,
        MISSING,
        MISMATCH
    }
}
