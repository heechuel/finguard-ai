package com.finguard.coreapi.domain.auth.service;

import com.finguard.coreapi.global.crypto.AesCryptoService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Redis 기반 Refresh Token 저장소.
 * Redis 유출 시에도 토큰 평문이 노출되지 않도록 HMAC-SHA256 지문만 저장하며,
 * 회전(Rotation) 및 로그아웃 시 즉시 무효화를 지원한다.
 */
@Component
@RequiredArgsConstructor
public class RefreshTokenStore {

    private static final String KEY_PREFIX = "finguard:refresh:";

    private final StringRedisTemplate redisTemplate;
    private final AesCryptoService aesCryptoService;

    public void save(Long userId, String refreshToken, long ttlMs) {
        String fingerprint = aesCryptoService.fingerprint(refreshToken);
        redisTemplate.opsForValue().set(key(userId), fingerprint, Duration.ofMillis(ttlMs));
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
}
