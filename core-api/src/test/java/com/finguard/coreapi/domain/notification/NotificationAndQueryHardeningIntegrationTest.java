package com.finguard.coreapi.domain.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finguard.coreapi.domain.alert.dto.AlertAnalysisRequest;
import com.finguard.coreapi.domain.alert.dto.AlertAnalysisResponse;
import com.finguard.coreapi.domain.alert.entity.Alert;
import com.finguard.coreapi.domain.alert.entity.AlertSeverity;
import com.finguard.coreapi.domain.alert.entity.AlertType;
import com.finguard.coreapi.domain.alert.repository.AlertRepository;
import com.finguard.coreapi.domain.alert.service.AlertDetectionService;
import com.finguard.coreapi.domain.auth.dto.LoginRequest;
import com.finguard.coreapi.domain.auth.dto.SignupRequest;
import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.domain.card.entity.CardConnection;
import com.finguard.coreapi.domain.card.repository.CardConnectionRepository;
import com.finguard.coreapi.domain.notification.entity.NotificationChannel;
import com.finguard.coreapi.domain.notification.entity.NotificationRetry;
import com.finguard.coreapi.domain.notification.entity.NotificationStatus;
import com.finguard.coreapi.domain.notification.repository.NotificationRetryRepository;
import com.finguard.coreapi.domain.notification.service.NotificationRetryScheduler;
import com.finguard.coreapi.domain.notification.service.NotificationSender;
import com.finguard.coreapi.domain.transaction.dto.TransactionPageResponse;
import com.finguard.coreapi.domain.transaction.entity.Transaction;
import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import com.finguard.coreapi.domain.transaction.repository.TransactionRepository;
import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.domain.user.repository.UserRepository;
import com.finguard.coreapi.global.config.AsyncConfig;
import com.finguard.coreapi.global.crypto.AesCryptoService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * 2순위 보안·가용성 강화(#8 알림 리스 회수/배치 격리, #9 거래 조회 DoS/LIKE 이스케이프, #10 이상거래 분석·비동기 큐 보호)
 * Testcontainers(MySQL 8.0 + Redis 7) 회귀 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class NotificationAndQueryHardeningIntegrationTest {

    private static final String TEST_JWT_KEY =
            Base64.getEncoder().encodeToString("finguard-test-jwt-secret-key-32b".getBytes());
    private static final String TEST_AES_KEY =
            Base64.getEncoder().encodeToString("finguard-test-aes-master-key-32b".getBytes());

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("finguard_p2_nq_test")
            .withUsername("test")
            .withPassword("test")
            .withCommand(
                    "--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00"
            );

    @Container
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", redis::getHost);
        registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "");
        registry.add("spring.data.redis.ssl.enabled", () -> "false");
        registry.add("finguard.security.jwt-secret-key", () -> TEST_JWT_KEY);
        registry.add("finguard.security.aes-master-key", () -> TEST_AES_KEY);
        registry.add("finguard.security.access-token-ttl-ms", () -> "1800000");
        registry.add("finguard.security.refresh-token-ttl-ms", () -> "604800000");
        registry.add("finguard.notification.scheduler-enabled", () -> "false");
        registry.add("finguard.notification.processing-lease-seconds", () -> "30");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private CardConnectionRepository cardConnectionRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private AlertRepository alertRepository;

    @Autowired
    private NotificationRetryRepository notificationRetryRepository;

    @Autowired
    private NotificationRetryScheduler notificationRetryScheduler;

    @Autowired
    private AlertDetectionService alertDetectionService;

    @Autowired
    private AesCryptoService aesCryptoService;

    @Autowired
    @Qualifier(AsyncConfig.NOTIFICATION_EXECUTOR)
    private Executor notificationTaskExecutor;

    @MockitoBean
    private NotificationSender notificationSender;

    @BeforeEach
    void setUp() {
        reset(notificationSender);
        doNothing().when(notificationSender).send(any(), any());
    }

    @Test
    @DisplayName("#8 PROCESSING 리스 만료 행은 스케줄러가 자동 회수해 재발송(SENT)하거나 최대 횟수 초과 시 DEAD_LETTER로 종결한다")
    void expiredProcessingLeaseRecoversAndIsolatesBatchFailures() throws Exception {
        signupAndLogin("lease@finguard.ai", "LeasePass123!", "리스유저");
        User user = userRepository.findByEmail("lease@finguard.ai").orElseThrow();

        // 1. 워커 크래시로 만료된 PROCESSING 행 (retryCount=0 < maxRetries=3) -> PENDING 회수 후 SENT 발송
        Alert recoverableAlert = alertRepository.save(Alert.create(
                user, null, AlertType.BUDGET_WARNING, AlertSeverity.WARNING,
                "리스 복구 테스트", "만료된 PROCESSING 복구"
        ));
        NotificationRetry stuckRetry = NotificationRetry.create(
                recoverableAlert, NotificationChannel.PUSH, Instant.now().minusSeconds(120)
        );
        stuckRetry.markProcessing(Instant.now().minusSeconds(60));
        stuckRetry = notificationRetryRepository.save(stuckRetry);

        // 2. 이미 2회 실패 후 3회차 처리 중 크래시한 독성 PROCESSING 행 -> 즉시 DEAD_LETTER 종결
        Alert poisonAlert = alertRepository.save(Alert.create(
                user, null, AlertType.BUDGET_EXCEEDED, AlertSeverity.CRITICAL,
                "리스 DLQ 테스트", "최대 횟수 도달 만료 행"
        ));
        NotificationRetry poisonRetry = NotificationRetry.create(
                poisonAlert, NotificationChannel.EMAIL, Instant.now().minusSeconds(120)
        );
        poisonRetry.recordFailure("1차 실패", Instant.now().minusSeconds(100));
        poisonRetry.recordFailure("2차 실패", Instant.now().minusSeconds(90));
        poisonRetry.markProcessing(Instant.now().minusSeconds(30));
        poisonRetry = notificationRetryRepository.save(poisonRetry);

        // 3. 배치 격리: 동일 배치 내 앞선 항목 발송 실패 시에도 뒤따르는 항목이 정상 SENT 완료됨
        Alert failItemAlert = alertRepository.save(Alert.create(
                user, null, AlertType.ANOMALY_NIGHT_SPEND, AlertSeverity.WARNING,
                "배치 격리 실패항목", "첫 번째 항목 실패"
        ));
        NotificationRetry failItem = notificationRetryRepository.save(
                NotificationRetry.create(failItemAlert, NotificationChannel.PUSH, Instant.now().minusSeconds(10))
        );

        Alert okItemAlert = alertRepository.save(Alert.create(
                user, null, AlertType.ANOMALY_HIGH_AMOUNT, AlertSeverity.CRITICAL,
                "배치 격리 정상항목", "두 번째 항목 성공"
        ));
        NotificationRetry okItem = notificationRetryRepository.save(
                NotificationRetry.create(okItemAlert, NotificationChannel.PUSH, Instant.now().minusSeconds(5))
        );

        doAnswer(invocation -> {
            NotificationSender.NotificationPayload payload = invocation.getArgument(1);
            if ("배치 격리 실패항목".equals(payload.title())) {
                throw new RuntimeException("외부 푸시 채널 단건 장애");
            }
            return null;
        }).when(notificationSender).send(any(), any());

        notificationRetryScheduler.processDueRetries(Instant.now());

        NotificationRetry recovered = notificationRetryRepository.findById(stuckRetry.getId()).orElseThrow();
        assertThat(recovered.getStatus()).isEqualTo(NotificationStatus.SENT);
        assertThat(recovered.getProcessingExpiresAt()).isNull();
        assertThat(recovered.getRetryCount()).isEqualTo(1);

        NotificationRetry deadLettered = notificationRetryRepository.findById(poisonRetry.getId()).orElseThrow();
        assertThat(deadLettered.getStatus()).isEqualTo(NotificationStatus.DEAD_LETTER);
        assertThat(deadLettered.getProcessingExpiresAt()).isNull();
        assertThat(deadLettered.getRetryCount()).isEqualTo(3);

        NotificationRetry failed = notificationRetryRepository.findById(failItem.getId()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(NotificationStatus.PENDING);
        assertThat(failed.getRetryCount()).isEqualTo(1);

        NotificationRetry succeeded = notificationRetryRepository.findById(okItem.getId()).orElseThrow();
        assertThat(succeeded.getStatus()).isEqualTo(NotificationStatus.SENT);
    }

    @Test
    @DisplayName("#9 LIKE 와일드카드 이스케이프, 오프셋·기간·검색어 길이 상한, TransactionPageResponse int 오버플로우 차단이 동작한다")
    void transactionQueryWildcardEscapeAndDosBounds() throws Exception {
        String token = signupAndLogin("txdos@finguard.ai", "TxDos123!", "조회보안유저");
        User user = userRepository.findByEmail("txdos@finguard.ai").orElseThrow();

        CardConnection card = cardConnectionRepository.save(CardConnection.connect(
                user,
                CardCompany.CARD_A,
                "조회보안카드",
                "1234-****-****-9999",
                aesCryptoService.encrypt("tx-dos-token"),
                aesCryptoService.fingerprint("CARD_A:tx-dos-token")
        ));

        transactionRepository.saveAll(List.of(
                Transaction.create(user, card, "W-1", "100%_특가!할인점", TransactionCategory.SHOPPING,
                        15_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-01T10:00:00Z")),
                Transaction.create(user, card, "W-2", "일반편의점", TransactionCategory.FOOD,
                        5_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-02T10:00:00Z"))
        ));

        // 1. '%' 와일드카드가 전체 스캔으로 오동작하지 않고 리터럴 '%' 포함 가맹점만 매칭됨
        mockMvc.perform(get("/api/v1/transactions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .param("merchantKeyword", "%"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].externalTxId").value("W-1"));

        // 2. '_' 및 '!' 이스케이프 문자도 리터럴로 매칭됨
        mockMvc.perform(get("/api/v1/transactions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .param("merchantKeyword", "_특가!"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].externalTxId").value("W-1"));

        // 3. 오프셋 페이지 상한(500) 초과 차단 (400)
        mockMvc.perform(get("/api/v1/transactions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .param("page", "501")
                        .param("size", "20"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("COMMON_400"));

        // 4. 검색어 길이 상한(50자) 초과 차단 (400)
        mockMvc.perform(get("/api/v1/transactions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .param("merchantKeyword", "가".repeat(51)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("COMMON_400"));

        // 5. 조회 기간 상한(366일) 초과 차단 (목록 & 기간별 카테고리 집계 모두 400)
        mockMvc.perform(get("/api/v1/transactions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .param("from", "2024-01-01T00:00:00Z")
                        .param("to", "2026-12-31T00:00:00Z"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("COMMON_400"));

        mockMvc.perform(get("/api/v1/transactions/summary/categories")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .param("from", "2024-01-01T00:00:00Z")
                        .param("to", "2026-12-31T00:00:00Z"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("COMMON_400"));

        // 6. TransactionPageResponse.of(page = Integer.MAX_VALUE) int 오버플로우 회귀 검증
        TransactionPageResponse overflowCheck =
                TransactionPageResponse.of(List.of(), Integer.MAX_VALUE, 20, 100L);
        assertThat(overflowCheck.hasNext()).isFalse();
    }

    @Test
    @DisplayName("#10 이상거래 분석 기간 상한(93일), 동시 분석 중복 알림 차단, 비동기 스레드 풀 큐 포화 시 500 무전파 폴백을 보장한다")
    void alertAnalysisBoundsConcurrencyIdempotencyAndAsyncQueueOverflow() throws Exception {
        String token = signupAndLogin("alertdos@finguard.ai", "AlertDos123!", "알림보안유저");
        User user = userRepository.findByEmail("alertdos@finguard.ai").orElseThrow();

        // 1. 분석 기간 93일 초과 요청 차단 (400)
        AlertAnalysisRequest overRange = new AlertAnalysisRequest(
                "2026-12",
                Instant.parse("2026-01-01T00:00:00Z"),
                Instant.parse("2026-12-31T00:00:00Z")
        );
        mockMvc.perform(post("/api/v1/alerts/analyze")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(overRange)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("COMMON_400"));

        // 2. 동일 사용자 동시 다중 분석 요청 시 DB 유니크 제약 + 사용자 직렬화로 정확히 1건만 생성
        CardConnection card = cardConnectionRepository.save(CardConnection.connect(
                user,
                CardCompany.CARD_B,
                "동시분석카드",
                "5678-****-****-4444",
                aesCryptoService.encrypt("alert-race-token"),
                aesCryptoService.fingerprint("CARD_B:alert-race-token")
        ));
        transactionRepository.save(Transaction.create(
                user, card, "RACE-HIGH-1", "고액백화점", TransactionCategory.SHOPPING,
                2_000_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-10T05:00:00Z")
        ));

        int threads = 4;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<AlertAnalysisResponse>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return alertDetectionService.analyzeUserSpending(user.getId(), "2026-12", null, null);
            }));
        }
        assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
        start.countDown();

        int totalCreated = 0;
        for (Future<AlertAnalysisResponse> f : futures) {
            totalCreated += f.get(10, TimeUnit.SECONDS).createdAnomalyAlertCount();
        }
        pool.shutdownNow();

        assertThat(totalCreated).isEqualTo(1);
        assertThat(alertRepository.findAllByUserIdOrderByCreatedAtDesc(
                user.getId(), org.springframework.data.domain.PageRequest.of(0, 10)).getTotalElements())
                .isEqualTo(1L);

        // 3. notificationTaskExecutor 큐(200) 포화 초과 제출 시 TaskRejectedException 미발생 (안전 폴백)
        CountDownLatch blockWorkers = new CountDownLatch(1);
        AtomicInteger submittedWithoutException = new AtomicInteger(0);
        try {
            for (int i = 0; i < 240; i++) {
                notificationTaskExecutor.execute(() -> {
                    try {
                        blockWorkers.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                });
                submittedWithoutException.incrementAndGet();
            }
        } finally {
            blockWorkers.countDown();
        }
        assertThat(submittedWithoutException.get()).isEqualTo(240);
    }

    private String signupAndLogin(String email, String password, String name) throws Exception {
        mockMvc.perform(post("/api/v1/auth/signup")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new SignupRequest(email, password, name))))
                .andExpect(status().isCreated());

        MvcResult loginResult = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest(email, password))))
                .andExpect(status().isOk())
                .andReturn();

        return objectMapper.readTree(loginResult.getResponse().getContentAsString())
                .path("data").path("accessToken").asText();
    }
}
