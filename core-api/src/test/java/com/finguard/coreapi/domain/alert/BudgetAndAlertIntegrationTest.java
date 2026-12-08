package com.finguard.coreapi.domain.alert;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finguard.coreapi.domain.alert.dto.AlertAnalysisRequest;
import com.finguard.coreapi.domain.alert.entity.Alert;
import com.finguard.coreapi.domain.alert.entity.AlertSeverity;
import com.finguard.coreapi.domain.alert.entity.AlertType;
import com.finguard.coreapi.domain.alert.repository.AlertRepository;
import com.finguard.coreapi.domain.auth.dto.LoginRequest;
import com.finguard.coreapi.domain.auth.dto.SignupRequest;
import com.finguard.coreapi.domain.budget.dto.BudgetUpsertRequest;
import com.finguard.coreapi.domain.budget.entity.BudgetCategory;
import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.domain.card.entity.CardConnection;
import com.finguard.coreapi.domain.card.repository.CardConnectionRepository;
import com.finguard.coreapi.domain.notification.entity.NotificationChannel;
import com.finguard.coreapi.domain.notification.entity.NotificationRetry;
import com.finguard.coreapi.domain.notification.entity.NotificationStatus;
import com.finguard.coreapi.domain.notification.repository.NotificationRetryRepository;
import com.finguard.coreapi.domain.notification.service.NotificationRetryScheduler;
import com.finguard.coreapi.domain.notification.service.NotificationSender;
import com.finguard.coreapi.domain.transaction.entity.Transaction;
import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import com.finguard.coreapi.domain.transaction.repository.TransactionRepository;
import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.domain.user.repository.UserRepository;
import com.finguard.coreapi.global.crypto.AesCryptoService;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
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
 * Testcontainers(MySQL 8.0 + Redis 7) 기반
 * 예산(budgets) 관리·초과 판단, 이상거래 탐지(alerts), {@code @Async} + DB 재시도(notification_retries) 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class BudgetAndAlertIntegrationTest {

    private static final String TEST_JWT_KEY =
            Base64.getEncoder().encodeToString("finguard-test-jwt-secret-key-32b".getBytes());
    private static final String TEST_AES_KEY =
            Base64.getEncoder().encodeToString("finguard-test-aes-master-key-32b".getBytes());

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("finguard_budget_alert_test")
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
        registry.add("finguard.notification.retry-base-delay-seconds", () -> "10");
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
    private AesCryptoService aesCryptoService;

    @MockitoBean
    private NotificationSender notificationSender;

    @BeforeEach
    void setUp() {
        reset(notificationSender);
        doNothing().when(notificationSender).send(any(), any());
    }

    @Test
    @DisplayName("예산 Upsert/진행률 조회, 이상거래 3종·예산 알림 생성(멱등), @Async 비동기 발송이 동작한다")
    void budgetEvaluationAnomalyDetectionAndAsyncDelivery() throws Exception {
        String userAToken = signupAndLogin("guardA@finguard.ai", "GuardPass123!", "가드유저A");
        String userBToken = signupAndLogin("guardB@finguard.ai", "GuardPass123!", "가드유저B");

        User userA = userRepository.findByEmail("guarda@finguard.ai").orElseThrow();
        CardConnection cardA = cardConnectionRepository.save(CardConnection.connect(
                userA,
                CardCompany.CARD_A,
                "주력 A카드",
                "1234-****-****-5678",
                aesCryptoService.encrypt("guard-token-a"),
                aesCryptoService.fingerprint("CARD_A:guard-token-a")
        ));

        // 1. 예산 설정 (TOTAL 500,000 / FOOD 200,000 → 100,000으로 Upsert 수정 / SHOPPING 100,000 / HEALTH 100,000)
        upsertBudget(userAToken, "2026-12", BudgetCategory.TOTAL, 500_000L, 80);
        Long foodBudgetId = upsertBudget(userAToken, "2026-12", BudgetCategory.FOOD, 200_000L, 80);
        Long foodBudgetUpdatedId = upsertBudget(userAToken, "2026-12", BudgetCategory.FOOD, 100_000L, 80);
        assertThat(foodBudgetUpdatedId).isEqualTo(foodBudgetId);
        upsertBudget(userAToken, "2026-12", BudgetCategory.SHOPPING, 100_000L, 80);
        Long healthBudgetId = upsertBudget(userAToken, "2026-12", BudgetCategory.HEALTH, 100_000L, 80);

        // 2. 테스트 거래 적재
        // - FOOD 85,000원 (예산 100,000원의 85% → WARNING)
        // - SHOPPING 1,500,000원 (고액 100만원 이상 ANOMALY_HIGH_AMOUNT + 예산 EXCEEDED)
        // - ENTERTAINMENT 99,000원 x 3건 (UTC 18:10~18:12 = KST 03:10~03:12 심야 + 5분 내 3회 반복)
        // - FOOD 50,000원 취소(CANCELED) → 집계 및 탐지에서 제외되어야 함
        transactionRepository.saveAll(List.of(
                Transaction.create(userA, cardA, "G-001", "정통한식당", TransactionCategory.FOOD,
                        85_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-03T03:00:00Z")),
                Transaction.create(userA, cardA, "G-002", "취소식당", TransactionCategory.FOOD,
                        50_000L, "KRW", TransactionStatus.CANCELED, Instant.parse("2026-12-03T04:00:00Z")),
                Transaction.create(userA, cardA, "G-003", "럭셔리 온라인몰", TransactionCategory.SHOPPING,
                        1_500_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-03T05:00:00Z")),
                Transaction.create(userA, cardA, "G-004", "해외 게임스토어", TransactionCategory.ENTERTAINMENT,
                        99_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-01T18:10:00Z")),
                Transaction.create(userA, cardA, "G-005", "해외 게임스토어", TransactionCategory.ENTERTAINMENT,
                        99_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-01T18:11:00Z")),
                Transaction.create(userA, cardA, "G-006", "해외 게임스토어", TransactionCategory.ENTERTAINMENT,
                        99_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-01T18:12:00Z"))
        ));

        // 3. 월별 예산 현황 조회 검증
        MvcResult budgetListResult = mockMvc.perform(get("/api/v1/budgets")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .param("month", "2026-12"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(4))
                .andReturn();

        JsonNode budgetItems = objectMapper.readTree(budgetListResult.getResponse().getContentAsString()).path("data");
        assertThat(findBudget(budgetItems, "FOOD").path("usageStatus").asText()).isEqualTo("WARNING");
        assertThat(findBudget(budgetItems, "FOOD").path("spentAmount").asLong()).isEqualTo(85_000L);
        assertThat(findBudget(budgetItems, "SHOPPING").path("usageStatus").asText()).isEqualTo("EXCEEDED");
        assertThat(findBudget(budgetItems, "TOTAL").path("usageStatus").asText()).isEqualTo("EXCEEDED");
        assertThat(findBudget(budgetItems, "HEALTH").path("usageStatus").asText()).isEqualTo("NORMAL");

        // 4. 타인 예산 삭제 차단(404) & 본인 예산 삭제 성공(200)
        mockMvc.perform(delete("/api/v1/budgets/{id}", healthBudgetId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userBToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("BUDGET_NOT_FOUND"));

        mockMvc.perform(delete("/api/v1/budgets/{id}", healthBudgetId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                .andExpect(status().isOk());

        // 5. 이상거래 탐지 + 예산 경고 분석 실행
        // 기대 알림: 고액(1) + 심야(3) + 단시간반복(1) = 이상거래 5건, 예산경고 FOOD(1) + 예산초과 SHOPPING/TOTAL(2) = 예산 3건
        MvcResult analyzeResult = mockMvc.perform(post("/api/v1/alerts/analyze")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new AlertAnalysisRequest("2026-12", null, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.analyzedTransactionCount").value(5))
                .andExpect(jsonPath("$.data.createdAnomalyAlertCount").value(5))
                .andExpect(jsonPath("$.data.createdBudgetAlertCount").value(3))
                .andReturn();

        // 6. 동일 분석 재실행 시 멱등성 보장 (중복 알림 0건)
        mockMvc.perform(post("/api/v1/alerts/analyze")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new AlertAnalysisRequest("2026-12", null, null))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.createdAnomalyAlertCount").value(0))
                .andExpect(jsonPath("$.data.createdBudgetAlertCount").value(0));

        // 7. @Async AFTER_COMMIT 비동기 발송으로 모든 NotificationRetry가 SENT 상태로 전이됨을 확인
        JsonNode createdAlerts = objectMapper.readTree(analyzeResult.getResponse().getContentAsString())
                .path("data").path("createdAlerts");
        Long firstAlertId = createdAlerts.get(0).path("alertId").asLong();

        waitUntilNotificationStatus(firstAlertId, NotificationStatus.SENT);

        // 8. 알림 목록 조회 및 읽음/무시 상태 변경
        mockMvc.perform(get("/api/v1/alerts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .param("status", "UNREAD"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(8));

        mockMvc.perform(patch("/api/v1/alerts/{id}/read", firstAlertId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("READ"))
                .andExpect(jsonPath("$.data.readAt").isNotEmpty());

        Long secondAlertId = createdAlerts.get(1).path("alertId").asLong();
        mockMvc.perform(patch("/api/v1/alerts/{id}/dismiss", secondAlertId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISMISSED"));
    }

    @Test
    @DisplayName("알림 발송 실패 시 지수 백오프로 PENDING 재시도 후 성공(SENT) 또는 3회 실패 시 DEAD_LETTER로 전이한다")
    void notificationRetryBackoffRecoveryAndDeadLetter() throws Exception {
        signupAndLogin("retryuser@finguard.ai", "RetryPass123!", "재시도유저");
        User user = userRepository.findByEmail("retryuser@finguard.ai").orElseThrow();

        // 시나리오 1: 1회차 실패 → 지수 백오프 예약(PENDING) → 2회차 스케줄러 재시도 성공(SENT)
        Alert recoveryAlert = alertRepository.save(Alert.create(
                user, null, AlertType.BUDGET_WARNING, AlertSeverity.WARNING,
                "[2026-12][FOOD] 재시도 복구 테스트", "일시적 발송 장애 복구 검증"
        ));
        NotificationRetry recoveryRetry = notificationRetryRepository.save(
                NotificationRetry.create(recoveryAlert, NotificationChannel.PUSH, Instant.now().minusSeconds(5))
        );

        doThrow(new RuntimeException("일시적 푸시 게이트웨이 타임아웃"))
                .doNothing()
                .when(notificationSender).send(any(), any());

        int firstBatch = notificationRetryScheduler.processDueRetries(Instant.now());
        assertThat(firstBatch).isGreaterThanOrEqualTo(1);

        NotificationRetry afterFirstFail = notificationRetryRepository.findById(recoveryRetry.getId()).orElseThrow();
        assertThat(afterFirstFail.getStatus()).isEqualTo(NotificationStatus.PENDING);
        assertThat(afterFirstFail.getRetryCount()).isEqualTo(1);
        assertThat(afterFirstFail.getLastErrorMessage()).contains("타임아웃");
        assertThat(afterFirstFail.getNextRetryAt()).isAfter(Instant.now());

        // 백오프 시간 경과 시점 기준으로 스케줄러 실행 → 2회차 성공(SENT)
        notificationRetryScheduler.processDueRetries(afterFirstFail.getNextRetryAt().plusSeconds(1));
        NotificationRetry afterRecovery = notificationRetryRepository.findById(recoveryRetry.getId()).orElseThrow();
        assertThat(afterRecovery.getStatus()).isEqualTo(NotificationStatus.SENT);
        assertThat(afterRecovery.getSentAt()).isNotNull();

        // 시나리오 2: 3회 연속 실패 → DEAD_LETTER 전이
        reset(notificationSender);
        doThrow(new RuntimeException("외부 알림 서버 영구 오류"))
                .when(notificationSender).send(any(), any());

        Alert dlqAlert = alertRepository.save(Alert.create(
                user, null, AlertType.ANOMALY_HIGH_AMOUNT, AlertSeverity.CRITICAL,
                "DLQ 테스트 알림", "최대 재시도 초과 검증"
        ));
        NotificationRetry dlqRetry = notificationRetryRepository.save(
                NotificationRetry.create(dlqAlert, NotificationChannel.EMAIL, Instant.now().minusSeconds(5))
        );

        Instant cursorTime = Instant.now();
        for (int attempt = 1; attempt <= 3; attempt++) {
            notificationRetryScheduler.processDueRetries(cursorTime);
            NotificationRetry current = notificationRetryRepository.findById(dlqRetry.getId()).orElseThrow();
            assertThat(current.getRetryCount()).isEqualTo(attempt);
            cursorTime = current.getNextRetryAt().plusSeconds(1);
        }

        NotificationRetry deadLettered = notificationRetryRepository.findById(dlqRetry.getId()).orElseThrow();
        assertThat(deadLettered.getStatus()).isEqualTo(NotificationStatus.DEAD_LETTER);
        assertThat(deadLettered.getRetryCount()).isEqualTo(3);
        assertThat(deadLettered.getLastErrorMessage()).contains("영구 오류");
    }

    private Long upsertBudget(
            String accessToken,
            String month,
            BudgetCategory category,
            long limitAmount,
            int thresholdPercent
    ) throws Exception {
        BudgetUpsertRequest req = new BudgetUpsertRequest(month, category, limitAmount, thresholdPercent);
        MvcResult result = mockMvc.perform(put("/api/v1/budgets")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("budgetId").asLong();
    }

    private JsonNode findBudget(JsonNode arrayNode, String categoryName) {
        for (JsonNode node : arrayNode) {
            if (categoryName.equals(node.path("category").asText())) {
                return node;
            }
        }
        throw new AssertionError("예산 카테고리를 찾을 수 없습니다: " + categoryName);
    }

    private void waitUntilNotificationStatus(Long alertId, NotificationStatus expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5_000L;
        while (System.currentTimeMillis() < deadline) {
            List<NotificationRetry> retries = notificationRetryRepository.findAllByAlertId(alertId);
            if (!retries.isEmpty() && retries.get(0).getStatus() == expected) {
                return;
            }
            Thread.sleep(100L);
        }
        List<NotificationRetry> retries = notificationRetryRepository.findAllByAlertId(alertId);
        assertThat(retries).isNotEmpty();
        assertThat(retries.get(0).getStatus()).isEqualTo(expected);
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

        JsonNode data = objectMapper.readTree(loginResult.getResponse().getContentAsString()).path("data");
        return data.path("accessToken").asText();
    }
}
