package com.finguard.coreapi.domain.transaction;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finguard.coreapi.domain.auth.dto.LoginRequest;
import com.finguard.coreapi.domain.auth.dto.SignupRequest;
import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.domain.card.entity.CardConnection;
import com.finguard.coreapi.domain.card.repository.CardConnectionRepository;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Testcontainers(MySQL 8.0 + Redis 7) 기반 QueryDSL 거래내역 동적 필터 조회 및 월별·기간별 지출 집계 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class TransactionQueryIntegrationTest {

    private static final String TEST_JWT_KEY =
            Base64.getEncoder().encodeToString("finguard-test-jwt-secret-key-32b".getBytes());
    private static final String TEST_AES_KEY =
            Base64.getEncoder().encodeToString("finguard-test-aes-master-key-32b".getBytes());

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("finguard_tx_query_test")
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
        registry.add("finguard.security.jwt-secret-key", () -> TEST_JWT_KEY);
        registry.add("finguard.security.aes-master-key", () -> TEST_AES_KEY);
        registry.add("finguard.security.access-token-ttl-ms", () -> "1800000");
        registry.add("finguard.security.refresh-token-ttl-ms", () -> "604800000");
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
    private AesCryptoService aesCryptoService;

    @Test
    @DisplayName("QueryDSL 동적 필터·페이징 조회와 월별/기간별 카테고리 지출 집계가 정확히 동작하고 타인 데이터와 격리된다")
    void dynamicSearchAndSpendingSummaryWithIsolation() throws Exception {
        String userAToken = signupAndLogin("txuserA@finguard.ai", "TxPass123!", "거래유저A");
        signupAndLogin("txuserB@finguard.ai", "TxPass123!", "거래유저B");

        User userA = userRepository.findByEmail("txusera@finguard.ai").orElseThrow();
        User userB = userRepository.findByEmail("txuserb@finguard.ai").orElseThrow();

        CardConnection cardA = cardConnectionRepository.save(CardConnection.connect(
                userA,
                CardCompany.CARD_A,
                "생활비 A카드",
                "1234-****-****-5678",
                aesCryptoService.encrypt("token-a-1"),
                aesCryptoService.fingerprint("CARD_A:token-a-1")
        ));
        CardConnection cardB = cardConnectionRepository.save(CardConnection.connect(
                userA,
                CardCompany.CARD_B,
                "쇼핑 B카드",
                "5678-****-****-9012",
                aesCryptoService.encrypt("token-b-1"),
                aesCryptoService.fingerprint("CARD_B:token-b-1")
        ));
        CardConnection userBCard = cardConnectionRepository.save(CardConnection.connect(
                userB,
                CardCompany.CARD_A,
                "타인 카드",
                "9999-****-****-0000",
                aesCryptoService.encrypt("token-other-1"),
                aesCryptoService.fingerprint("CARD_A:token-other-1")
        ));

        // User A 거래 6건 (12월 승인 4건, 12월 취소 1건, 11월 말 경계 1건) + User B 거래 1건
        transactionRepository.saveAll(List.of(
                Transaction.create(userA, cardA, "A-001", "스타벅스 강남점", TransactionCategory.FOOD,
                        10_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-08T09:00:00Z")),
                Transaction.create(userA, cardA, "A-002", "스타벅스 역삼점", TransactionCategory.FOOD,
                        20_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-05T12:00:00Z")),
                Transaction.create(userA, cardB, "B-001", "무신사 스토어", TransactionCategory.SHOPPING,
                        70_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-03T15:00:00Z")),
                Transaction.create(userA, cardB, "B-002", "무신사 스토어", TransactionCategory.SHOPPING,
                        50_000L, "KRW", TransactionStatus.CANCELED, Instant.parse("2026-12-02T10:00:00Z")),
                // UTC 12월 시작 경계 정확히 포함 검증
                Transaction.create(userA, cardA, "A-003", "카카오택시", TransactionCategory.TRANSPORT,
                        0L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-01T00:00:00Z")),
                // UTC 11월 마지막 초 (12월 집계에서 제외되어야 함)
                Transaction.create(userA, cardA, "A-NOV", "이마트 11월", TransactionCategory.FOOD,
                        99_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-11-30T23:59:59Z")),
                // 타인 데이터 (User A 조회/집계에 절대 포함되면 안 됨)
                Transaction.create(userB, userBCard, "OTHER-001", "타인 고액결제", TransactionCategory.SHOPPING,
                        5_000_000L, "KRW", TransactionStatus.APPROVED, Instant.parse("2026-12-06T00:00:00Z"))
        ));

        // 1. 기본 페이징 조회 (User A 6건 중 최신 2건, cardCompany/cardAlias JOIN 프로젝션 확인)
        mockMvc.perform(get("/api/v1/transactions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .param("page", "0")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.totalElements").value(6))
                .andExpect(jsonPath("$.data.totalPages").value(3))
                .andExpect(jsonPath("$.data.hasNext").value(true))
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].externalTxId").value("A-001"))
                .andExpect(jsonPath("$.data.items[0].cardCompany").value("CARD_A"))
                .andExpect(jsonPath("$.data.items[0].cardAlias").value("생활비 A카드"))
                .andExpect(jsonPath("$.data.items[1].externalTxId").value("A-002"));

        // 2. 다중 동적 필터 (카드사/카테고리/가맹점/금액범위/기간/상태)
        mockMvc.perform(get("/api/v1/transactions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .param("from", "2026-12-01T00:00:00Z")
                        .param("to", "2026-12-31T23:59:59Z")
                        .param("category", "FOOD")
                        .param("cardConnectionId", String.valueOf(cardA.getId()))
                        .param("status", "APPROVED")
                        .param("merchantKeyword", "스타벅스")
                        .param("minAmount", "15000")
                        .param("maxAmount", "30000"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].externalTxId").value("A-002"))
                .andExpect(jsonPath("$.data.items[0].amount").value(20000));

        // 3. 월별·카테고리별 지출 집계 (2026-12: 승인 100,000원 4건 / 취소 50,000원 1건)
        // 카테고리 내림차순: SHOPPING 70,000(70.0%), FOOD 30,000(30.0%), TRANSPORT 0(0.0%)
        mockMvc.perform(get("/api/v1/transactions/summary/monthly")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .param("month", "2026-12"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.month").value("2026-12"))
                .andExpect(jsonPath("$.data.totalApprovedAmount").value(100000))
                .andExpect(jsonPath("$.data.totalApprovedCount").value(4))
                .andExpect(jsonPath("$.data.totalCanceledAmount").value(50000))
                .andExpect(jsonPath("$.data.totalCanceledCount").value(1))
                .andExpect(jsonPath("$.data.categories.length()").value(3))
                .andExpect(jsonPath("$.data.categories[0].category").value("SHOPPING"))
                .andExpect(jsonPath("$.data.categories[0].totalAmount").value(70000))
                .andExpect(jsonPath("$.data.categories[0].ratioPercent").value(70.0))
                .andExpect(jsonPath("$.data.categories[1].category").value("FOOD"))
                .andExpect(jsonPath("$.data.categories[1].totalAmount").value(30000))
                .andExpect(jsonPath("$.data.categories[1].transactionCount").value(2))
                .andExpect(jsonPath("$.data.categories[1].ratioPercent").value(30.0));

        // 4. 거래가 없는 월 조회 시 0원 및 빈 리스트 반환
        mockMvc.perform(get("/api/v1/transactions/summary/monthly")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .param("month", "2025-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalApprovedAmount").value(0))
                .andExpect(jsonPath("$.data.categories").isEmpty());

        // 5. 임의 기간 카테고리별 집계 (2026-12-04 ~ 2026-12-09: FOOD 30,000원 2건만 집계)
        mockMvc.perform(get("/api/v1/transactions/summary/categories")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .param("from", "2026-12-04T00:00:00Z")
                        .param("to", "2026-12-09T00:00:00Z"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalApprovedAmount").value(30000))
                .andExpect(jsonPath("$.data.totalApprovedCount").value(2))
                .andExpect(jsonPath("$.data.categories.length()").value(1))
                .andExpect(jsonPath("$.data.categories[0].category").value("FOOD"))
                .andExpect(jsonPath("$.data.categories[0].ratioPercent").value(100.0));

        // 6. 잘못된 파라미터 검증 (400 COMMON_400)
        mockMvc.perform(get("/api/v1/transactions")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .param("minAmount", "50000")
                        .param("maxAmount", "10000"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("COMMON_400"));

        mockMvc.perform(get("/api/v1/transactions/summary/monthly")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .param("month", "2026-13"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("COMMON_400"));

        mockMvc.perform(get("/api/v1/transactions/summary/categories")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .param("from", "2026-12-10T00:00:00Z")
                        .param("to", "2026-12-01T00:00:00Z"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("COMMON_400"));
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
