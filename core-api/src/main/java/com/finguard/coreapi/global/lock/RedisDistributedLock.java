package com.finguard.coreapi.global.lock;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * Redis {@code SET NX PX} + Lua 소유자 검증 해제 기반 경량 분산 락 유틸리티.
 *
 * <p>동일 카드의 동시 증분 동기화 및 교차 사용자의 동일 카드 토큰 동시 최초 연동을 직렬화하며,
 * 해제 시 자신이 획득한 토큰과 일치하는 경우에만 키를 삭제해 타 워커의 락 오삭제를 방지한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RedisDistributedLock {

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('get', KEYS[1]) == ARGV[1] then
                return redis.call('del', KEYS[1])
            end
            return 0
            """,
            Long.class
    );

    private final StringRedisTemplate stringRedisTemplate;

    public Optional<String> tryLock(String key, Duration ttl) {
        String lockToken = UUID.randomUUID().toString();
        Boolean acquired = stringRedisTemplate.opsForValue().setIfAbsent(key, lockToken, ttl);
        if (Boolean.TRUE.equals(acquired)) {
            return Optional.of(lockToken);
        }
        return Optional.empty();
    }

    public void unlock(String key, String lockToken) {
        if (lockToken == null) {
            return;
        }
        try {
            stringRedisTemplate.execute(UNLOCK_SCRIPT, List.of(key), lockToken);
        } catch (RuntimeException ex) {
            log.warn("Redis 분산 락 해제 중 오류 발생(TTL 만료로 자동 해제 예정): key={}", key, ex);
        }
    }
}
