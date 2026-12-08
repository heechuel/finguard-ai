package com.finguard.coreapi.domain.transaction.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finguard.coreapi.domain.transaction.dto.MonthlySpendingSummaryResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/**
 * 월별·카테고리별 지출 집계 Redis Cache-Aside 서비스.
 *
 * <p>운영 안전 설계:
 * <ul>
 *   <li>Redis 장애 시 예외를 전파하지 않고 DB 조회로 안전 폴백한다(Fail-Open).</li>
 *   <li>사용자별 캐시 키 인덱스 Set을 관리해 {@code KEYS *} 블로킹 명령 없이 {@code UNLINK}로 무효화한다.</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MonthlySummaryCacheService {

    private static final String SUMMARY_KEY_PREFIX = "finguard:summary:monthly:";
    private static final String USER_INDEX_KEY_PREFIX = "finguard:summary:monthly:keys:";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    @Value("${finguard.cache.monthly-summary-ttl-seconds:600}")
    private long ttlSeconds;

    public Optional<MonthlySpendingSummaryResponse> get(Long userId, String month) {
        String key = buildSummaryKey(userId, month);
        try {
            String cached = redisTemplate.opsForValue().get(key);
            if (cached == null || cached.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(cached, MonthlySpendingSummaryResponse.class));
        } catch (JsonProcessingException | RuntimeException ex) {
            log.warn("월별 집계 Redis 캐시 조회 실패(DB 폴백): userId={}, month={}, reason={}",
                    userId, month, ex.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public void put(Long userId, String month, MonthlySpendingSummaryResponse summary) {
        String key = buildSummaryKey(userId, month);
        String indexKey = buildUserIndexKey(userId);
        try {
            String json = objectMapper.writeValueAsString(summary);
            Duration ttl = Duration.ofSeconds(Math.max(1L, ttlSeconds));
            redisTemplate.opsForValue().set(key, json, ttl);
            redisTemplate.opsForSet().add(indexKey, key);
            redisTemplate.expire(indexKey, ttl.plusMinutes(5));
        } catch (JsonProcessingException | RuntimeException ex) {
            log.warn("월별 집계 Redis 캐시 저장 실패(무시): userId={}, month={}, reason={}",
                    userId, month, ex.getClass().getSimpleName());
        }
    }

    /**
     * 거래내역 증분 동기화·로그아웃·계정 비활성화 시 해당 사용자의 모든 월별 집계 캐시를 비블로킹 UNLINK로 무효화한다.
     * Redis 인덱스 Set 오염에 대비해 반드시 {@code finguard:summary:monthly:{userId}:} 접두사가 일치하는 키만 삭제한다.
     */
    public void evictUserSummaries(Long userId) {
        String indexKey = buildUserIndexKey(userId);
        String expectedPrefix = SUMMARY_KEY_PREFIX + userId + ":";
        try {
            Set<String> keys = redisTemplate.opsForSet().members(indexKey);
            List<String> toDelete = new ArrayList<>();
            int rejectedCount = 0;
            if (keys != null && !keys.isEmpty()) {
                for (String key : keys) {
                    if (key != null && key.startsWith(expectedPrefix)) {
                        toDelete.add(key);
                    } else {
                        rejectedCount++;
                    }
                }
            }
            if (rejectedCount > 0) {
                log.warn("월별 집계 캐시 인덱스에서 허용되지 않은 키 {}건이 감지되어 UNLINK에서 제외되었습니다: userId={}",
                        rejectedCount, userId);
            }
            toDelete.add(indexKey);
            redisTemplate.unlink(toDelete);
        } catch (RuntimeException ex) {
            log.warn("월별 집계 Redis 캐시 무효화 실패: userId={}, reason={}",
                    userId, ex.getClass().getSimpleName());
        }
    }

    private static String buildSummaryKey(Long userId, String month) {
        return SUMMARY_KEY_PREFIX + userId + ":" + month;
    }

    private static String buildUserIndexKey(Long userId) {
        return USER_INDEX_KEY_PREFIX + userId;
    }
}
