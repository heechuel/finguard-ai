package com.finguard.coreapi.domain.card;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finguard.coreapi.domain.auth.dto.LoginRequest;
import com.finguard.coreapi.domain.auth.dto.SignupRequest;
import com.finguard.coreapi.domain.card.dto.ConnectCardRequest;
import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.domain.card.entity.CardConnection;
import com.finguard.coreapi.domain.card.entity.CardConnectionStatus;
import com.finguard.coreapi.domain.card.repository.CardConnectionRepository;
import com.finguard.coreapi.domain.transaction.entity.Transaction;
import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import com.finguard.coreapi.domain.transaction.repository.TransactionRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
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
 * Testcontainers(MySQL 8.0 + Redis 7) + 로컬 Mock HTTP 카드사 서버 기반
 * 카드 연동(AES-256-GCM·지문 중복차단) 및 거래내역 증분 동기화(Adapter + JdbcTemplate 배치 업서트) 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class CardIntegrationTest {

    private static final String TEST_JWT_KEY =
            Base64.getEncoder().encodeToString("finguard-test-jwt-secret-key-32b".getBytes());
    private static final String TEST_AES_KEY =
            Base64.getEncoder().encodeToString("finguard-test-aes-master-key-32b".getBytes());

    private static final String VALID_CARD_A_TOKEN = "secret-card-a-token-001";
    private static final String VALID_CARD_B_TOKEN = "secret-card-b-token-001";

    private static final ObjectMapper SERVER_MAPPER = new ObjectMapper().findAndRegisterModules();
    private static final HttpServer MOCK_CARD_HTTP_SERVER = startMockCardServer();
    private static final AtomicBoolean CARD_A_OUTAGE = new AtomicBoolean(false);
    private static final AtomicReference<String> LAST_CARD_A_FROM_PARAM = new AtomicReference<>();
    private static final List<Map<String, Object>> CARD_A_ITEMS = new CopyOnWriteArrayList<>();
    private static final List<Map<String, Object>> CARD_B_ITEMS = new CopyOnWriteArrayList<>();

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("finguard_card_test")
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
                () -> "http://localhost:" + MOCK_CARD_HTTP_SERVER.getAddress().getPort());
        registry.add("finguard.external.sync-page-size", () -> "2");
        registry.add("finguard.external.sync-overlap-seconds", () -> "300");
    }

    @AfterAll
    static void stopMockServer() {
        MOCK_CARD_HTTP_SERVER.stop(0);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private CardConnectionRepository cardConnectionRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @BeforeEach
    void resetMockCardState() {
        CARD_A_OUTAGE.set(false);
        LAST_CARD_A_FROM_PARAM.set(null);
        CARD_A_ITEMS.clear();
        CARD_B_ITEMS.clear();

        CARD_A_ITEMS.addAll(List.of(
                cardATx("CA-TX-001", "스타벅스 강남점", "FOOD", 6_500L, "APPROVED", "2026-12-03T08:00:00Z"),
                cardATx("CA-TX-002", "카카오택시", "TRANSPORT", 14_200L, "APPROVED", "2026-12-03T07:00:00Z"),
                cardATx("CA-TX-003", "쿠팡", "SHOPPING", 58_900L, "APPROVED", "2026-12-03T06:00:00Z"),
                cardATx("CA-TX-004", "한국전력공사", "UTILITY", 67_400L, "APPROVED", "2026-12-03T05:00:00Z"),
                cardATx("CA-TX-005", "교보문고", "UNKNOWN_CAT", 22_000L, "APPROVED", "2026-12-03T04:00:00Z")
        ));

        CARD_B_ITEMS.addAll(List.of(
                cardBTx("CB-TX-101", "이마트 성수점", "FOOD", 84_300L, "APPROVED", "2026-12-03T08:30:00Z"),
                cardBTx("CB-TX-102", "무신사 스토어", "SHOPPING", 129_000L, "CANCELED", "2026-12-03T07:30:00Z"),
                cardBTx("CB-TX-103", "넷플릭스", "ENTERTAINMENT", 17_000L, "APPROVED", "2026-12-03T06:30:00Z")
        ));
    }

    @Test
    @DisplayName("카드사 A/B 연동, AES-256 암호화·지문 중복차단, 다중 페이지 증분 동기화 및 멱등 업서트가 동작한다")
    void cardConnectionAndIncrementalSyncLifecycle() throws Exception {
        String userAToken = signupAndLogin("carduserA@finguard.ai", "CardPass123!", "카드유저A");
        String userBToken = signupAndLogin("carduserB@finguard.ai", "CardPass123!", "카드유저B");

        // 1. 잘못된 토큰 연동 거부 (400)
        ConnectCardRequest invalidTokenReq = new ConnectCardRequest(CardCompany.CARD_A, "wrong-token", "실패카드");
        mockMvc.perform(post("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidTokenReq)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("CARD_INVALID_TOKEN"));

        // 2. 카드사 A 정상 연동 (201) + 응답 평문 미노출 + DB 암호화 저장 검증
        ConnectCardRequest cardAReq = new ConnectCardRequest(CardCompany.CARD_A, VALID_CARD_A_TOKEN, "메인 A카드");
        MvcResult connectAResult = mockMvc.perform(post("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cardAReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.cardCompany").value("CARD_A"))
                .andExpect(jsonPath("$.data.cardAlias").value("메인 A카드"))
                .andExpect(jsonPath("$.data.maskedCardNumber").value("1234-****-****-5678"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andReturn();

        String connectABody = connectAResult.getResponse().getContentAsString();
        assertThat(connectABody).doesNotContain(VALID_CARD_A_TOKEN);

        Long cardAConnectionId = objectMapper.readTree(connectABody).path("data").path("connectionId").asLong();
        CardConnection savedCardA = cardConnectionRepository.findById(cardAConnectionId).orElseThrow();
        assertThat(savedCardA.getEncryptedCardToken()).isNotEqualTo(VALID_CARD_A_TOKEN);
        assertThat(savedCardA.getTokenFingerprint()).hasSize(64);

        // 3. 동일 카드 중복 연동 차단 (409)
        mockMvc.perform(post("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cardAReq)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CARD_DUPLICATE_CONNECTION"));

        // 4. 카드사 A 1차 동기화 (size=2 커서 3페이지 순회 → 5건 전량 신규 적재)
        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardAConnectionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fetchedCount").value(5))
                .andExpect(jsonPath("$.data.insertedCount").value(5))
                .andExpect(jsonPath("$.data.skippedOrUpdatedCount").value(0))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.lastSyncedAt").isNotEmpty());

        assertThat(LAST_CARD_A_FROM_PARAM.get()).isNull();
        List<Transaction> afterFirstSync = transactionRepository.findAllByCardConnectionIdOrderByTransactedAtDesc(cardAConnectionId);
        assertThat(afterFirstSync).hasSize(5);
        assertThat(afterFirstSync.get(0).getExternalTxId()).isEqualTo("CA-TX-001");
        assertThat(afterFirstSync.get(0).getTransactedAt()).isEqualTo(Instant.parse("2026-12-03T08:00:00Z"));
        assertThat(afterFirstSync.get(4).getCategory()).isEqualTo(TransactionCategory.ETC);

        // 5. 카드사 A 2차 증분 동기화: 기존 1건 취소(CANCELED) + 신규 1건 추가 → 멱등 업서트 검증
        CARD_A_ITEMS.clear();
        CARD_A_ITEMS.addAll(List.of(
                cardATx("CA-TX-001", "스타벅스 강남점", "FOOD", 6_500L, "CANCELED", "2026-12-03T08:00:00Z"),
                cardATx("CA-TX-006", "배달의민족", "FOOD", 24_500L, "APPROVED", "2026-12-03T09:00:00Z")
        ));

        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardAConnectionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.syncedFrom").isNotEmpty())
                .andExpect(jsonPath("$.data.fetchedCount").value(2))
                .andExpect(jsonPath("$.data.insertedCount").value(1))
                .andExpect(jsonPath("$.data.skippedOrUpdatedCount").value(1));

        assertThat(LAST_CARD_A_FROM_PARAM.get()).isNotBlank();
        List<Transaction> afterSecondSync = transactionRepository.findAllByCardConnectionIdOrderByTransactedAtDesc(cardAConnectionId);
        assertThat(afterSecondSync).hasSize(6);
        Transaction canceledTx = afterSecondSync.stream()
                .filter(tx -> tx.getExternalTxId().equals("CA-TX-001"))
                .findFirst()
                .orElseThrow();
        assertThat(canceledTx.getStatus()).isEqualTo(TransactionStatus.CANCELED);

        // 6. 카드사 B 연동 (별칭 미입력 → 카드사 상품명 자동 적용) & 오프셋 페이징(limit=2) 동기화
        ConnectCardRequest cardBReq = new ConnectCardRequest(CardCompany.CARD_B, VALID_CARD_B_TOKEN, null);
        MvcResult connectBResult = mockMvc.perform(post("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(cardBReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.cardCompany").value("CARD_B"))
                .andExpect(jsonPath("$.data.cardAlias").value("B카드 스마트"))
                .andExpect(jsonPath("$.data.maskedCardNumber").value("5678-****-****-9012"))
                .andReturn();

        Long cardBConnectionId = objectMapper.readTree(connectBResult.getResponse().getContentAsString())
                .path("data").path("connectionId").asLong();

        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardBConnectionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fetchedCount").value(3))
                .andExpect(jsonPath("$.data.insertedCount").value(3));

        assertThat(transactionRepository.countByCardConnectionId(cardBConnectionId)).isEqualTo(3L);

        // 7. 내 카드 목록 조회 (2건) 및 타인 카드 접근 차단 (404)
        mockMvc.perform(get("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardAConnectionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userBToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("CARD_NOT_FOUND"));

        // 8. 외부 카드사 503 장애 시 502 응답 + SYNC_FAILED 기록 → 장애 복구 후 재동기화 시 ACTIVE 복귀
        CARD_A_OUTAGE.set(true);
        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardAConnectionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.code").value("CARD_EXTERNAL_API_ERROR"));

        assertThat(cardConnectionRepository.findById(cardAConnectionId).orElseThrow().getStatus())
                .isEqualTo(CardConnectionStatus.SYNC_FAILED);

        CARD_A_OUTAGE.set(false);
        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardAConnectionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));

        // 9. 카드 해지(DISCONNECTED) → 동기화 차단(400) → 동일 토큰 재연동(ACTIVE 복구 + 새 랜덤 IV 암호문)
        String oldEncryptedToken = cardConnectionRepository.findById(cardAConnectionId)
                .orElseThrow()
                .getEncryptedCardToken();

        mockMvc.perform(delete("/api/v1/cards/connections/{id}", cardAConnectionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISCONNECTED"));

        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardAConnectionId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("CARD_DISCONNECTED"));

        ConnectCardRequest reconnectReq = new ConnectCardRequest(CardCompany.CARD_A, VALID_CARD_A_TOKEN, "재연동 A카드");
        mockMvc.perform(post("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(reconnectReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.connectionId").value(cardAConnectionId))
                .andExpect(jsonPath("$.data.cardAlias").value("재연동 A카드"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));

        CardConnection reconnected = cardConnectionRepository.findById(cardAConnectionId).orElseThrow();
        assertThat(reconnected.getEncryptedCardToken()).isNotEqualTo(oldEncryptedToken);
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

    private static HttpServer startMockCardServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);

            server.createContext("/mock/card-a/cards/verify", exchange -> {
                if (CARD_A_OUTAGE.get()) {
                    writeJson(exchange, 503, Map.of("code", "MOCK_FORCED_FAILURE", "message", "CARD_A outage"));
                    return;
                }
                String token = exchange.getRequestHeaders().getFirst("X-Card-Token");
                if (!VALID_CARD_A_TOKEN.equals(token)) {
                    writeJson(exchange, 401, Map.of("code", "MOCK_INVALID_TOKEN", "message", "invalid token"));
                    return;
                }
                writeJson(exchange, 200, Map.of(
                        "valid", true,
                        "cardCompany", "CARD_A",
                        "cardName", "A카드 플러스",
                        "maskedCardNumber", "1234-****-****-5678"
                ));
            });

            server.createContext("/mock/card-a/transactions", exchange -> {
                if (CARD_A_OUTAGE.get()) {
                    writeJson(exchange, 503, Map.of("code", "MOCK_FORCED_FAILURE", "message", "CARD_A outage"));
                    return;
                }
                String token = exchange.getRequestHeaders().getFirst("X-Card-Token");
                if (!VALID_CARD_A_TOKEN.equals(token)) {
                    writeJson(exchange, 401, Map.of("code", "MOCK_INVALID_TOKEN", "message", "invalid token"));
                    return;
                }
                Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
                LAST_CARD_A_FROM_PARAM.set(query.get("from"));
                String cursor = query.get("cursor");
                int size = Integer.parseInt(query.getOrDefault("size", "20"));

                List<Map<String, Object>> snapshot = List.copyOf(CARD_A_ITEMS);
                int start = 0;
                if (cursor != null && !cursor.isBlank()) {
                    start = snapshot.size();
                    for (int i = 0; i < snapshot.size(); i++) {
                        if (cursor.equals(snapshot.get(i).get("txId"))) {
                            start = i + 1;
                            break;
                        }
                    }
                }
                int end = Math.min(start + size, snapshot.size());
                List<Map<String, Object>> pageItems = start < snapshot.size() ? snapshot.subList(start, end) : List.of();
                boolean hasNext = end < snapshot.size();
                String nextCursor = hasNext ? (String) pageItems.get(pageItems.size() - 1).get("txId") : null;

                Map<String, Object> body = new HashMap<>();
                body.put("items", pageItems);
                body.put("nextCursor", nextCursor);
                body.put("hasNext", hasNext);
                writeJson(exchange, 200, body);
            });

            server.createContext("/mock/card-b/auth/check", exchange -> {
                String token = exchange.getRequestHeaders().getFirst("X-Card-Token");
                if (!VALID_CARD_B_TOKEN.equals(token)) {
                    writeJson(exchange, 401, Map.of("code", "MOCK_INVALID_TOKEN", "message", "invalid token"));
                    return;
                }
                writeJson(exchange, 200, Map.of(
                        "resultCode", "OK",
                        "issuer", "CARD_B",
                        "productName", "B카드 스마트",
                        "maskedNo", "5678-****-****-9012"
                ));
            });

            server.createContext("/mock/card-b/approvals", exchange -> {
                String token = exchange.getRequestHeaders().getFirst("X-Card-Token");
                if (!VALID_CARD_B_TOKEN.equals(token)) {
                    writeJson(exchange, 401, Map.of("code", "MOCK_INVALID_TOKEN", "message", "invalid token"));
                    return;
                }
                Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
                int page = Integer.parseInt(query.getOrDefault("page", "0"));
                int limit = Integer.parseInt(query.getOrDefault("limit", "20"));

                List<Map<String, Object>> snapshot = List.copyOf(CARD_B_ITEMS);
                int start = page * limit;
                int end = Math.min(start + limit, snapshot.size());
                List<Map<String, Object>> pageItems = start < snapshot.size() ? snapshot.subList(start, end) : List.of();
                boolean hasMore = end < snapshot.size();

                writeJson(exchange, 200, Map.of(
                        "approvals", pageItems,
                        "page", page,
                        "limit", limit,
                        "totalCount", snapshot.size(),
                        "hasMore", hasMore
                ));
            });

            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException("테스트용 Mock HTTP 서버 기동 실패", ex);
        }
    }

    private static void writeJson(HttpExchange exchange, int statusCode, Object payload) throws IOException {
        byte[] bytes = SERVER_MAPPER.writeValueAsBytes(payload);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(statusCode, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new HashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return map;
        }
        for (String pair : rawQuery.split("&")) {
            int idx = pair.indexOf('=');
            if (idx > 0) {
                String key = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8);
                String val = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8);
                map.put(key, val);
            }
        }
        return map;
    }

    private static Map<String, Object> cardATx(
            String txId,
            String merchantName,
            String category,
            long amount,
            String status,
            String approvedAt
    ) {
        return Map.of(
                "txId", txId,
                "merchantName", merchantName,
                "category", category,
                "amount", amount,
                "currency", "KRW",
                "status", status,
                "approvedAt", approvedAt
        );
    }

    private static Map<String, Object> cardBTx(
            String approvalNo,
            String storeName,
            String mccCategory,
            long approvedAmount,
            String approvalStatus,
            String transactedAt
    ) {
        return Map.of(
                "approvalNo", approvalNo,
                "storeName", storeName,
                "mccCategory", mccCategory,
                "approvedAmount", approvedAmount,
                "currencyCode", "KRW",
                "approvalStatus", approvalStatus,
                "transactedAt", transactedAt
        );
    }
}
