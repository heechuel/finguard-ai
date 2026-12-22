package com.finguard.coreapi.domain.card;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finguard.coreapi.domain.auth.dto.LoginRequest;
import com.finguard.coreapi.domain.auth.dto.SignupRequest;
import com.finguard.coreapi.domain.card.dto.ConnectCardRequest;
import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Testcontainers(MySQL 8.0 + Redis 7) + 로컬 Mock HTTP 서버 기반
 * 외부 카드사 Resilience4j(CircuitBreaker / Retry / Bulkhead) 및 RestClient Timeout 통합 검증 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class CardResilienceIntegrationTest {

    private static final String TEST_JWT_KEY =
            Base64.getEncoder().encodeToString("finguard-test-jwt-secret-key-32b".getBytes());
    private static final String TEST_AES_KEY =
            Base64.getEncoder().encodeToString("finguard-test-aes-master-key-32b".getBytes());

    private static final String VALID_TOKEN_A = "resil-card-a-token";
    private static final String VALID_TOKEN_B = "resil-card-b-token";

    private static final ObjectMapper SERVER_MAPPER = new ObjectMapper().findAndRegisterModules();
    private static final AtomicInteger CARD_A_TX_CALL_COUNT = new AtomicInteger(0);
    private static final AtomicInteger CARD_A_FAIL_REMAINING = new AtomicInteger(0);
    private static final AtomicLong CARD_A_DELAY_MS = new AtomicLong(0);
    private static final HttpServer MOCK_SERVER = startMockServer();

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("finguard_resilience_test")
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
        registry.add("finguard.external.mock-card-base-url",
                () -> "http://localhost:" + MOCK_SERVER.getAddress().getPort());
        registry.add("finguard.external.connect-timeout-ms", () -> "500");
        registry.add("finguard.external.read-timeout-ms", () -> "500");
        registry.add("resilience4j.retry.instances.cardA.wait-duration", () -> "50ms");
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @BeforeEach
    void resetState() {
        CARD_A_TX_CALL_COUNT.set(0);
        CARD_A_FAIL_REMAINING.set(0);
        CARD_A_DELAY_MS.set(0);
        circuitBreakerRegistry.circuitBreaker("cardA").reset();
        circuitBreakerRegistry.circuitBreaker("cardB").reset();
    }

    @AfterAll
    static void stopServer() {
        MOCK_SERVER.stop(0);
    }

    @Test
    @DisplayName("일시적 1회 503 오류는 조회 전용 Retry로 자동 복구되어 200 OK를 반환한다")
    void transient503RecoversViaRetry() throws Exception {
        String token = signupAndLogin("retry@finguard.ai", "RetryPass123!", "재시도유저");
        long cardAId = connectCard(token, CardCompany.CARD_A, VALID_TOKEN_A + "-retry", "A카드-재시도");

        // 1회차 호출만 503 실패, 2회차(Retry)에서 정상 200 반환
        CARD_A_FAIL_REMAINING.set(1);

        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardAId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.fetchedCount").value(1));

        assertThat(CARD_A_TX_CALL_COUNT.get()).isEqualTo(2);
        assertThat(circuitBreakerRegistry.circuitBreaker("cardA").getState())
                .isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    @DisplayName("카드사 A 연속 503 장애로 서킷이 OPEN되면 즉시 503 Fail-Fast하며 카드사 B는 격리되어 정상 동작한다")
    void circuitBreakerOpensAndIsolatesCardB() throws Exception {
        String token = signupAndLogin("isolate@finguard.ai", "IsoPass123!", "격리유저");
        long cardAId = connectCard(token, CardCompany.CARD_A, VALID_TOKEN_A + "-iso", "A카드-격리");
        long cardBId = connectCard(token, CardCompany.CARD_B, VALID_TOKEN_B + "-iso", "B카드-격리");

        // 카드사 A 지속 503 주입 (verifyCard 1회 성공 + sync 3회 실패 = 총 4호출, 실패율 75% >= 50% -> OPEN)
        CARD_A_FAIL_REMAINING.set(100);

        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardAId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.error.code").value("CARD_EXTERNAL_API_ERROR"));
        }

        assertThat(circuitBreakerRegistry.circuitBreaker("cardA").getState())
                .isEqualTo(CircuitBreaker.State.OPEN);

        int callsBeforeOpen = CARD_A_TX_CALL_COUNT.get();

        // 서킷 OPEN 이후 요청은 외부 서버 호출 없이 즉시 503 CARD_CIRCUIT_OPEN 반환
        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardAId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("CARD_CIRCUIT_OPEN"));

        assertThat(CARD_A_TX_CALL_COUNT.get()).isEqualTo(callsBeforeOpen);

        // 카드사 B는 독립 인스턴스(cardB)로 완벽 격리되어 정상 동기화 성공
        assertThat(circuitBreakerRegistry.circuitBreaker("cardB").getState())
                .isEqualTo(CircuitBreaker.State.CLOSED);

        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardBId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.fetchedCount").value(1));
    }

    @Test
    @DisplayName("사용자 오입력(401 INVALID_CARD_TOKEN) 반복 시에는 CircuitBreaker가 OPEN되지 않는다")
    void invalidCardTokenDoesNotTripCircuitBreaker() throws Exception {
        String token = signupAndLogin("badtoken@finguard.ai", "BadTok123!", "토큰오입력유저");

        for (int i = 0; i < 6; i++) {
            mockMvc.perform(post("/api/v1/cards/connections")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(
                                    new ConnectCardRequest(CardCompany.CARD_A, "wrong-token-" + i, "오입력"))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error.code").value("CARD_INVALID_TOKEN"));
        }

        CircuitBreaker cbA = circuitBreakerRegistry.circuitBreaker("cardA");
        assertThat(cbA.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(cbA.getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @Test
    @DisplayName("Read Timeout(500ms) 초과 시 즉시 차단되며 Retry Storm 방지를 위해 재시도하지 않는다")
    void readTimeoutFailsWithoutRetry() throws Exception {
        String token = signupAndLogin("timeout@finguard.ai", "TimePass123!", "타임아웃유저");
        long cardAId = connectCard(token, CardCompany.CARD_A, VALID_TOKEN_A + "-timeout", "A카드-타임아웃");

        // Read Timeout(500ms)보다 긴 1200ms 지연 주입
        CARD_A_DELAY_MS.set(1_200L);

        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardAId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.code").value("CARD_EXTERNAL_API_ERROR"));

        // 타임아웃은 ExternalCardTimeoutException으로 분리되어 Retry하지 않고 정확히 1회만 호출됨
        assertThat(CARD_A_TX_CALL_COUNT.get()).isEqualTo(1);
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

    private long connectCard(String jwt, CardCompany company, String cardToken, String alias) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwt)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new ConnectCardRequest(company, cardToken, alias))))
                .andExpect(status().isCreated())
                .andReturn();

        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("connectionId").asLong();
    }

    private static HttpServer startMockServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
            server.setExecutor(Executors.newFixedThreadPool(8));

            server.createContext("/mock/card-a/cards/verify", exchange -> {
                String token = exchange.getRequestHeaders().getFirst("X-Card-Token");
                if (token == null || !token.startsWith(VALID_TOKEN_A)) {
                    writeJson(exchange, 401, Map.of("error", "UNAUTHORIZED"));
                    return;
                }
                writeJson(exchange, 200, Map.of(
                        "valid", true,
                        "cardCompany", "CARD_A",
                        "cardName", "Mock A카드",
                        "maskedCardNumber", "1111-****-****-1111"
                ));
            });

            server.createContext("/mock/card-a/transactions", exchange -> {
                CARD_A_TX_CALL_COUNT.incrementAndGet();
                long delay = CARD_A_DELAY_MS.get();
                if (delay > 0) {
                    try {
                        Thread.sleep(delay);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }
                if (CARD_A_FAIL_REMAINING.getAndUpdate(v -> v > 0 ? v - 1 : 0) > 0) {
                    writeJson(exchange, 503, Map.of("error", "SERVICE_UNAVAILABLE"));
                    return;
                }
                writeJson(exchange, 200, Map.of(
                        "items", List.of(Map.of(
                                "txId", "RESIL-A-1",
                                "merchantName", "스타벅스",
                                "category", "FOOD",
                                "amount", 5500,
                                "currency", "KRW",
                                "status", "APPROVED",
                                "approvedAt", Instant.parse("2026-12-01T09:00:00Z").toString()
                        )),
                        "nextCursor", "",
                        "hasNext", false
                ));
            });

            server.createContext("/mock/card-b/auth/check", exchange -> {
                String token = exchange.getRequestHeaders().getFirst("X-Card-Token");
                if (token == null || !token.startsWith(VALID_TOKEN_B)) {
                    writeJson(exchange, 401, Map.of("error", "UNAUTHORIZED"));
                    return;
                }
                writeJson(exchange, 200, Map.of(
                        "resultCode", "OK",
                        "issuer", "CARD_B",
                        "productName", "Mock B카드",
                        "maskedNo", "2222-****-****-2222"
                ));
            });

            server.createContext("/mock/card-b/approvals", exchange -> writeJson(exchange, 200, Map.of(
                    "approvals", List.of(Map.of(
                            "approvalNo", "RESIL-B-1",
                            "storeName", "쿠팡",
                            "mccCategory", "SHOPPING",
                            "approvedAmount", 19000,
                            "currencyCode", "KRW",
                            "approvalStatus", "APPROVED",
                            "transactedAt", Instant.parse("2026-12-01T10:00:00Z").toString()
                    )),
                    "page", 0,
                    "limit", 100,
                    "totalCount", 1,
                    "hasMore", false
            )));

            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException("테스트용 Mock HTTP 서버 기동 실패", e);
        }
    }

    private static void writeJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = SERVER_MAPPER.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
