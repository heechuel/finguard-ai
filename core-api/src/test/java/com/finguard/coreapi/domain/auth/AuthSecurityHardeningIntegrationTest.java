package com.finguard.coreapi.domain.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finguard.coreapi.domain.alert.entity.Alert;
import com.finguard.coreapi.domain.alert.entity.AlertSeverity;
import com.finguard.coreapi.domain.alert.entity.AlertType;
import com.finguard.coreapi.domain.alert.repository.AlertRepository;
import com.finguard.coreapi.domain.auth.dto.LoginRequest;
import com.finguard.coreapi.domain.auth.dto.RefreshTokenRequest;
import com.finguard.coreapi.domain.auth.dto.SignupRequest;
import com.finguard.coreapi.domain.auth.service.AuthService;
import com.finguard.coreapi.domain.auth.service.RefreshTokenStore;
import com.finguard.coreapi.domain.auth.service.RefreshTokenStore.RotationResult;
import com.finguard.coreapi.domain.notification.entity.NotificationChannel;
import com.finguard.coreapi.domain.notification.entity.NotificationRetry;
import com.finguard.coreapi.domain.notification.entity.NotificationStatus;
import com.finguard.coreapi.domain.notification.repository.NotificationRetryRepository;
import com.finguard.coreapi.domain.notification.service.NotificationRetryPersistenceService;
import com.finguard.coreapi.domain.notification.service.NotificationRetryPersistenceService.DispatchTarget;
import com.finguard.coreapi.domain.transaction.service.MonthlySummaryCacheService;
import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.domain.user.repository.UserRepository;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 1순위 보안 패치(인증·암호화·Redis 인증 및 캐시 격리 7건) 회귀·동시성 통합 테스트.
 *
 * <p>Testcontainers MySQL 8.0 + 비밀번호 인증({@code --requirepass})이 활성화된 Redis 7 환경에서 검증한다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AuthSecurityHardeningIntegrationTest {

    private static final String TEST_JWT_KEY =
            Base64.getEncoder().encodeToString("finguard-hardening-jwt-secret-32b".getBytes());
    private static final String TEST_AES_KEY =
            Base64.getEncoder().encodeToString("finguard-hardening-aes-master-32".getBytes());
    private static final String TEST_REDIS_PASSWORD = "finguard-test-redis-auth-secret";

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("finguard_security_test")
            .withUsername("test")
            .withPassword("test")
            .withCommand(
                    "--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00"
            );

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379)
            .withCommand("redis-server", "--appendonly", "no", "--requirepass", TEST_REDIS_PASSWORD);

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> TEST_REDIS_PASSWORD);
        registry.add("spring.data.redis.ssl.enabled", () -> "false");
        registry.add("finguard.security.jwt-secret-key", () -> TEST_JWT_KEY);
        registry.add("finguard.security.aes-master-key", () -> TEST_AES_KEY);
        registry.add("finguard.security.access-token-ttl-ms", () -> "1800000");
        registry.add("finguard.security.refresh-token-ttl-ms", () -> "604800000");
        registry.add("finguard.notification.scheduler-enabled", () -> "false");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AuthService authService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenStore refreshTokenStore;

    @Autowired
    private MonthlySummaryCacheService monthlySummaryCacheService;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private AlertRepository alertRepository;

    @Autowired
    private NotificationRetryRepository notificationRetryRepository;

    @Autowired
    private NotificationRetryPersistenceService notificationRetryPersistenceService;

    @Test
    @DisplayName("[#1] BCrypt 72 UTF-8바이트 초과 비밀번호는 가입·로그인(API 및 서비스 직접 호출)에서 모두 차단된다")
    void bcrypt72Utf8ByteLimitBlocksMultibyteAndSuffixTruncation() throws Exception {
        // 한글 25자 = 75 UTF-8바이트 (UTF-16 기준 25자로 @Size는 통과하지만 @MaxUtf8Bytes(72)가 차단해야 함)
        String korean75Bytes = "가".repeat(25);
        SignupRequest oversizedSignup = new SignupRequest("bcrypt-over@finguard.ai", korean75Bytes, "테스터");
        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(oversizedSignup)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("COMMON_400"));

        // 한글 24자 = 정확히 72 UTF-8바이트 → 정상 가입 가능
        String korean72Bytes = "가".repeat(24);
        SignupRequest exactSignup = new SignupRequest("bcrypt-exact@finguard.ai", korean72Bytes, "테스터");
        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(exactSignup)))
                .andExpect(status().isCreated());

        // 앞 72바이트가 동일하고 접미사만 붙인 73바이트 비밀번호로 로그인 시 HTTP 400 차단
        LoginRequest truncatedAttack = new LoginRequest("bcrypt-exact@finguard.ai", korean72Bytes + "A");
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(truncatedAttack)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("COMMON_400"));

        // 서비스 계층 직접 호출에서도 72바이트 초과 입력은 절삭 통과 없이 INVALID_CREDENTIALS로 차단
        assertThatThrownBy(() -> authService.login(truncatedAttack))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_CREDENTIALS);

        // 정확히 가입한 72바이트 비밀번호로는 로그인 성공
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest("bcrypt-exact@finguard.ai", korean72Bytes))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty());
    }

    @Test
    @DisplayName("[#7] 로그인 시 비밀번호 검증 전 비활성·탈퇴 계정 상태(403)를 노출하지 않는다")
    void loginDoesNotExposeAccountStatusOracleBeforePasswordVerification() throws Exception {
        String inactiveEmail = "oracle-inactive@finguard.ai";
        String withdrawnEmail = "oracle-withdrawn@finguard.ai";
        String activeEmail = "oracle-active@finguard.ai";
        String password = "CorrectPassword123!";

        signup(inactiveEmail, password, "비활성회원");
        signup(withdrawnEmail, password, "탈퇴회원");
        signup(activeEmail, password, "활성회원");

        User inactiveUser = userRepository.findByEmail(inactiveEmail).orElseThrow();
        inactiveUser.deactivate();
        userRepository.save(inactiveUser);

        User withdrawnUser = userRepository.findByEmail(withdrawnEmail).orElseThrow();
        withdrawnUser.withdraw();
        userRepository.save(withdrawnUser);

        // 오답 비밀번호로는 ACTIVE, INACTIVE, WITHDRAWN, 미등록 계정 모두 동일하게 401 AUTH_INVALID_CREDENTIALS 반환
        for (String email : List.of(activeEmail, inactiveEmail, withdrawnEmail, "not-registered@finguard.ai")) {
            mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new LoginRequest(email, "WrongPassword123!"))))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error.code").value("AUTH_INVALID_CREDENTIALS"));
        }

        // 정답 비밀번호를 제출한 본인에게만 403 USER_INACTIVE 반환
        for (String email : List.of(inactiveEmail, withdrawnEmail)) {
            mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(new LoginRequest(email, password))))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error.code").value("USER_INACTIVE"));
        }
    }

    @Test
    @DisplayName("[#5] 로그아웃 직후 기존 Access JWT와 월별 요약 캐시가 즉시 무효화되며, 계정 비활성화 시 API 및 대기 알림이 차단된다")
    void logoutAndDeactivationImmediatelyRevokeAccessTokenCacheAndPendingNotifications() throws Exception {
        String email = "revocation-test@finguard.ai";
        String password = "RevokePassword123!";
        signup(email, password, "폐기테스터");
        User user = userRepository.findByEmail(email).orElseThrow();

        JsonNode login1 = login(email, password);
        String accessToken1 = login1.path("accessToken").asText();

        // 월별 지출 집계 조회 → Redis 캐시 적재 확인
        mockMvc.perform(get("/api/v1/transactions/summary/monthly")
                        .param("month", "2026-12")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken1))
                .andExpect(status().isOk());

        String summaryCacheKey = "finguard:summary:monthly:" + user.getId() + ":2026-12";
        assertThat(redisTemplate.hasKey(summaryCacheKey)).isTrue();

        // 로그아웃 수행
        mockMvc.perform(post("/api/v1/auth/logout")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken1))
                .andExpect(status().isOk());

        // 로그아웃 직후 월별 요약 캐시 즉시 삭제 확인
        assertThat(redisTemplate.hasKey(summaryCacheKey)).isFalse();

        // 로그아웃 이전 Access JWT로 보호 API 호출 시 즉시 401 AUTH_INVALID_TOKEN 차단
        mockMvc.perform(get("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken1))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("AUTH_INVALID_TOKEN"));

        mockMvc.perform(get("/api/v1/transactions/summary/monthly")
                        .param("month", "2026-12")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken1))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("AUTH_INVALID_TOKEN"));

        // 로그아웃 직후 재로그인한 새 Access JWT는 정상 동작
        JsonNode login2 = login(email, password);
        String accessToken2 = login2.path("accessToken").asText();
        mockMvc.perform(get("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken2))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(email));

        // 대기 알림 생성 후 계정을 DB에서 INACTIVE로 전환
        Alert alert = alertRepository.save(Alert.create(
                user,
                null,
                AlertType.ANOMALY_HIGH_AMOUNT,
                AlertSeverity.WARNING,
                "테스트 알림",
                "비활성화 전 생성된 알림"
        ));
        NotificationRetry retry = notificationRetryRepository.save(
                NotificationRetry.create(alert, NotificationChannel.EMAIL, Instant.now().minusSeconds(5))
        );

        user.deactivate();
        userRepository.save(user);

        // 비활성화 직후 기존 Access JWT로 모든 보호 API 호출 시 403 USER_INACTIVE 차단
        mockMvc.perform(get("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken2))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("USER_INACTIVE"));

        mockMvc.perform(get("/api/v1/transactions/summary/monthly")
                        .param("month", "2026-12")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken2))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("USER_INACTIVE"));

        // 대기 알림 발송 선점 시 비활성 계정 알림은 발송 취소(DEAD_LETTER)되고 페이로드를 반환하지 않는다
        Optional<DispatchTarget> target = notificationRetryPersistenceService.claimAndLoad(retry.getId());
        assertThat(target).isEmpty();
        NotificationRetry updatedRetry = notificationRetryRepository.findById(retry.getId()).orElseThrow();
        assertThat(updatedRetry.getStatus()).isEqualTo(NotificationStatus.DEAD_LETTER);
    }

    @Test
    @DisplayName("[#6] 동시 /refresh 경합 시 정확히 1건만 성공하며, 선행 /logout 후 회전 시도는 세션을 부활시키지 못한다")
    void atomicRefreshRotationPreventsDoubleIssuanceAndLogoutResurrection() throws Exception {
        String email = "race-refresh@finguard.ai";
        String password = "RacePassword123!";
        signup(email, password, "경합테스터");
        User user = userRepository.findByEmail(email).orElseThrow();

        JsonNode loginData = login(email, password);
        String refreshToken1 = loginData.path("refreshToken").asText();

        // 1. 동일 Refresh Token으로 5개 스레드 동시 /refresh 요청
        int concurrency = 5;
        CyclicBarrier barrier = new CyclicBarrier(concurrency);
        ExecutorService executor = Executors.newFixedThreadPool(concurrency);
        List<Future<Integer>> futures = new ArrayList<>();
        String body = objectMapper.writeValueAsString(new RefreshTokenRequest(refreshToken1));

        try {
            for (int i = 0; i < concurrency; i++) {
                futures.add(executor.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    MvcResult result = mockMvc.perform(post("/api/v1/auth/refresh")
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(body))
                            .andReturn();
                    return result.getResponse().getStatus();
                }));
            }

            List<Integer> statuses = new ArrayList<>();
            for (Future<Integer> future : futures) {
                statuses.add(future.get(15, TimeUnit.SECONDS));
            }

            long successCount = statuses.stream().filter(s -> s == 200).count();
            long unauthorizedCount = statuses.stream().filter(s -> s == 401).count();
            assertThat(successCount).isEqualTo(1L);
            assertThat(unauthorizedCount).isEqualTo(concurrency - 1L);
        } finally {
            executor.shutdownNow();
        }

        // 2. Refresh vs Logout 경합 방어: 로그아웃(Redis DEL) 완료 후 Lua CAS 회전 시도 시 세션 부활 차단
        JsonNode loginAfter = login(email, password);
        String activeRefresh = loginAfter.path("refreshToken").asText();

        refreshTokenStore.delete(user.getId());
        RotationResult resultAfterLogout = refreshTokenStore.rotateIfMatches(
                user.getId(),
                activeRefresh,
                "forged-or-raced-new-refresh-token",
                604_800_000L
        );
        assertThat(resultAfterLogout).isEqualTo(RotationResult.MISSING);
        assertThat(redisTemplate.hasKey("finguard:refresh:" + user.getId())).isFalse();
    }

    @Test
    @DisplayName("[#4] MonthlySummaryCacheService.evictUserSummaries는 인덱스 Set에 주입된 타 사용자/인증 키를 UNLINK하지 않는다")
    void cacheEvictionRejectsInjectedForeignKeys() {
        Long victimUserId = 9001L;
        Long targetUserId = 9002L;

        String ownSummaryKey = "finguard:summary:monthly:" + victimUserId + ":2026-12";
        String ownIndexKey = "finguard:summary:monthly:keys:" + victimUserId;
        String foreignSummaryKey = "finguard:summary:monthly:" + targetUserId + ":2026-12";
        String foreignRefreshKey = "finguard:refresh:" + targetUserId;

        redisTemplate.opsForValue().set(ownSummaryKey, "{\"total\":1000}");
        redisTemplate.opsForValue().set(foreignSummaryKey, "{\"total\":2000}");
        redisTemplate.opsForValue().set(foreignRefreshKey, "valid-refresh-fingerprint");

        // 인덱스 Set에 정상 키와 함께 타 사용자 캐시 키·Refresh 키가 오염 주입된 상황 시뮬레이션
        redisTemplate.opsForSet().add(ownIndexKey, ownSummaryKey, foreignSummaryKey, foreignRefreshKey);

        monthlySummaryCacheService.evictUserSummaries(victimUserId);

        assertThat(redisTemplate.hasKey(ownSummaryKey)).isFalse();
        assertThat(redisTemplate.hasKey(ownIndexKey)).isFalse();
        assertThat(redisTemplate.hasKey(foreignSummaryKey)).isTrue();
        assertThat(redisTemplate.hasKey(foreignRefreshKey)).isTrue();
    }

    private void signup(String email, String password, String name) throws Exception {
        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SignupRequest(email, password, name))))
                .andExpect(status().isCreated());
    }

    private JsonNode login(String email, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest(email, password))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }
}
