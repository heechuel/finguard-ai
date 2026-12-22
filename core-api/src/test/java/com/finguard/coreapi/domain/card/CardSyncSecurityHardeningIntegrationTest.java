package com.finguard.coreapi.domain.card;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finguard.coreapi.domain.auth.dto.LoginRequest;
import com.finguard.coreapi.domain.auth.dto.SignupRequest;
import com.finguard.coreapi.domain.card.dto.ConnectCardRequest;
import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.domain.card.entity.CardConnection;
import com.finguard.coreapi.domain.card.entity.CardConnectionStatus;
import com.finguard.coreapi.domain.card.repository.CardConnectionRepository;
import com.finguard.coreapi.domain.transaction.entity.Transaction;
import com.finguard.coreapi.domain.transaction.repository.TransactionRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
 * 2순위 보안·가용성 강화(#11 동기화 힙 버퍼링·동시성 락, #12-1 교차 사용자 토큰 차단, #12-2 해지-동기화 TOCTOU,
 * #12-3 외부 커서 URI 템플릿 주입·순환 차단, #12-4 독성 거래 페이로드 격리, #12-5 4xx 서킷 격리·피해자 상태 보호·사용자별 동시성 격리)
 * Testcontainers(MySQL 8.0 + Redis 7) 회귀 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class CardSyncSecurityHardeningIntegrationTest {

    private static final String TEST_JWT_KEY =
            Base64.getEncoder().encodeToString("finguard-test-jwt-secret-key-32b".getBytes());
    private static final String TEST_AES_KEY =
            Base64.getEncoder().encodeToString("finguard-test-aes-master-key-32b".getBytes());

    private static final ObjectMapper SERVER_MAPPER = new ObjectMapper().findAndRegisterModules();
    private static final HttpServer MOCK_SERVER = startMockServer();

    private enum TxMode {
        NORMAL,
        CURSOR_TEMPLATE_AND_CYCLE,
        POISON_PILL,
        EXCESSIVE_ITEMS,
        HTTP_400_CLIENT_ERROR
    }

    private static final AtomicReference<TxMode> TX_MODE = new AtomicReference<>(TxMode.NORMAL);
    private static final List<String> RECEIVED_CURSORS = new CopyOnWriteArrayList<>();
    private static final AtomicInteger TX_REQUEST_COUNT = new AtomicInteger(0);
    private static final AtomicReference<CountDownLatch> TX_ENTERED_LATCH = new AtomicReference<>();
    private static final AtomicReference<CountDownLatch> TX_RELEASE_LATCH = new AtomicReference<>();
    private static final AtomicReference<CountDownLatch> VERIFY_ENTERED_LATCH = new AtomicReference<>();
    private static final AtomicReference<CountDownLatch> VERIFY_RELEASE_LATCH = new AtomicReference<>();
    private static final AtomicReference<String> VERIFY_SLOW_TOKEN_PREFIX = new AtomicReference<>();

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("finguard_p2_card_test")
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
        registry.add("finguard.external.sync-page-size", () -> "4");
        registry.add("finguard.external.max-sync-pages", () -> "5");
        registry.add("finguard.external.max-sync-page-items", () -> "10");
        registry.add("finguard.external.max-sync-total-transactions", () -> "12");
        registry.add("finguard.external.sync-deadline-ms", () -> "5000");
        registry.add("finguard.external.per-user-max-concurrent-calls", () -> "2");
        registry.add("finguard.external.connect-timeout-ms", () -> "2000");
        registry.add("finguard.external.read-timeout-ms", () -> "4000");
    }

    @AfterAll
    static void stopMockServer() {
        MOCK_SERVER.stop(0);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private CardConnectionRepository cardConnectionRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @BeforeEach
    void resetState() {
        TX_MODE.set(TxMode.NORMAL);
        RECEIVED_CURSORS.clear();
        TX_REQUEST_COUNT.set(0);
        TX_ENTERED_LATCH.set(null);
        TX_RELEASE_LATCH.set(null);
        VERIFY_ENTERED_LATCH.set(null);
        VERIFY_RELEASE_LATCH.set(null);
        VERIFY_SLOW_TOKEN_PREFIX.set(null);
        circuitBreakerRegistry.circuitBreaker("cardA").reset();
        circuitBreakerRegistry.circuitBreaker("cardB").reset();
    }

    @Test
    @DisplayName("#12-1 타 계정에 활성 연동 중인 카드 토큰은 중복 등록이 차단되고, 기존 계정 해지 후에는 연동 가능하다")
    void crossUserSharedActiveCardTokenBlockedUntilDisconnected() throws Exception {
        String userAToken = signupAndLogin("ownerA@finguard.ai", "OwnerPass123!", "카드소유자A");
        String userBToken = signupAndLogin("otherB@finguard.ai", "OtherPass123!", "타사용자B");
        String sharedCardToken = "shared-card-token-unique-001";

        long cardAId = connectCard(userAToken, CardCompany.CARD_A, sharedCardToken, "A의 카드");

        // 타 사용자 B가 동일 활성 토큰 연동 시도 -> 409 CARD_DUPLICATE_CONNECTION 차단
        mockMvc.perform(post("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new ConnectCardRequest(CardCompany.CARD_A, sharedCardToken, "B의 도용 시도"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CARD_DUPLICATE_CONNECTION"));

        // 기존 소유자 A가 카드 해지(DISCONNECTED) -> 이후 B가 정상 연동 가능
        mockMvc.perform(delete("/api/v1/cards/connections/{id}", cardAId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISCONNECTED"));

        mockMvc.perform(post("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new ConnectCardRequest(CardCompany.CARD_A, sharedCardToken, "해지 후 정상 연동"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));
    }

    @Test
    @DisplayName("#12-2 동기화 진행 중 카드 해지(disconnect)가 먼저 커밋되면 DISCONNECTED 카드가 ACTIVE로 부활하지 않는다")
    void disconnectDuringInFlightSyncDoesNotResurrectCard() throws Exception {
        String token = signupAndLogin("toctou@finguard.ai", "Toctou123!", "해지경합유저");
        long cardId = connectCard(token, CardCompany.CARD_A, "toctou-token-001", "해지경합카드");

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TX_ENTERED_LATCH.set(entered);
        TX_RELEASE_LATCH.set(release);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<MvcResult> syncFuture = pool.submit(() -> mockMvc.perform(
                        post("/api/v1/cards/connections/{id}/sync", cardId)
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn());

        // 동기화가 외부 HTTP 호출 구간에 진입한 상태에서 카드 해지 실행
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
        mockMvc.perform(delete("/api/v1/cards/connections/{id}", cardId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISCONNECTED"));

        // 외부 HTTP 응답 해제 -> 저장 트랜잭션이 FOR UPDATE로 DISCONNECTED 상태를 감지해 400 차단
        release.countDown();
        MvcResult syncResult = syncFuture.get(10, TimeUnit.SECONDS);
        pool.shutdownNow();

        assertThat(syncResult.getResponse().getStatus()).isEqualTo(400);
        assertThat(syncResult.getResponse().getContentAsString()).contains("CARD_DISCONNECTED");

        // DB 최종 상태는 DISCONNECTED 유지 + stale 거래 0건
        CardConnection persisted = cardConnectionRepository.findById(cardId).orElseThrow();
        assertThat(persisted.getStatus()).isEqualTo(CardConnectionStatus.DISCONNECTED);
        assertThat(transactionRepository.countByCardConnectionId(cardId)).isZero();

        // 단조 증가 lastSyncedAt 회귀 검증
        Instant newer = Instant.parse("2026-12-10T10:00:00Z");
        Instant older = Instant.parse("2026-12-09T10:00:00Z");
        CardConnection activeCheck = CardConnection.connect(
                persisted.getUser(), CardCompany.CARD_A, "단조검증", "1111-****", "enc", "fp");
        activeCheck.markSynced(newer);
        activeCheck.markSynced(older);
        assertThat(activeCheck.getLastSyncedAt()).isEqualTo(newer);
    }

    @Test
    @DisplayName("#12-3 & #11 외부 커서에 '{1}' 템플릿 구문이 포함돼도 400 없이 안전 전달되고 다단계 순환(A->B->A) 시 즉시 중단된다")
    void cursorUriTemplateInjectionSafeAndMultiStepCycleTerminates() throws Exception {
        String token = signupAndLogin("cursorsec@finguard.ai", "CursorSec123!", "커서보안유저");
        long cardId = connectCard(token, CardCompany.CARD_A, "cursor-sec-token-001", "커서보안카드");

        TX_MODE.set(TxMode.CURSOR_TEMPLATE_AND_CYCLE);

        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fetchedCount").value(3))
                .andExpect(jsonPath("$.data.insertedCount").value(3));

        assertThat(RECEIVED_CURSORS).containsExactly("{1}", "cur-b");
        assertThat(TX_REQUEST_COUNT.get()).isEqualTo(3);
    }

    @Test
    @DisplayName("#11 단일 동기화 수집 상한 초과 시 502로 안전 중단하며, 동일 카드 동시 동기화는 Redis 분산 락으로 409 차단한다")
    void syncTotalCapAndPerConnectionConcurrentSyncLock() throws Exception {
        String token = signupAndLogin("synclimit@finguard.ai", "SyncLim123!", "동기화상한유저");
        long cardId = connectCard(token, CardCompany.CARD_A, "sync-limit-token-001", "상한테스트카드");

        // 1. 수집 건수 상한(12건) 초과 스트림 -> OOM 전 502 안전 차단 및 lastSyncedAt 미진행
        TX_MODE.set(TxMode.EXCESSIVE_ITEMS);
        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.code").value("CARD_EXTERNAL_API_ERROR"));

        assertThat(cardConnectionRepository.findById(cardId).orElseThrow().getLastSyncedAt()).isNull();

        // 2. 동일 카드 동시 동기화 시 2번째 요청은 Redis 분산 락에 의해 즉시 409 CARD_SYNC_IN_PROGRESS 차단
        TX_MODE.set(TxMode.NORMAL);
        TX_REQUEST_COUNT.set(0);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TX_ENTERED_LATCH.set(entered);
        TX_RELEASE_LATCH.set(release);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<MvcResult> firstSync = pool.submit(() -> mockMvc.perform(
                        post("/api/v1/cards/connections/{id}/sync", cardId)
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn());

        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("CARD_SYNC_IN_PROGRESS"));

        release.countDown();
        assertThat(firstSync.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(200);
        pool.shutdownNow();

        // 2번째 동시 요청은 외부 HTTP 호출을 발생시키지 않았어야 함
        assertThat(TX_REQUEST_COUNT.get()).isEqualTo(1);
        assertThat(cardConnectionRepository.findById(cardId).orElseThrow().getStatus())
                .isEqualTo(CardConnectionStatus.ACTIVE);
    }

    @Test
    @DisplayName("#12-4 배치 내 독성 레코드(null 시각·음수 금액·길이 초과 가맹점명)는 격리 스킵되고 정상 거래만 적재된다")
    void poisonPillRecordsAreSkippedWhileValidTransactionsPersist() throws Exception {
        String token = signupAndLogin("poison@finguard.ai", "Poison123!", "독성격리유저");
        long cardId = connectCard(token, CardCompany.CARD_A, "poison-token-001", "독성격리카드");

        TX_MODE.set(TxMode.POISON_PILL);

        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fetchedCount").value(1))
                .andExpect(jsonPath("$.data.insertedCount").value(1));

        List<Transaction> saved = transactionRepository.findAllByCardConnectionIdOrderByTransactedAtDesc(cardId);
        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).getExternalTxId()).isEqualTo("VALID-TX-001");
    }

    @Test
    @DisplayName("#12-5 4xx 오류는 전역 서킷을 열지 않으며, 서킷 OPEN 시 피해자 카드는 ACTIVE 유지, 단일 사용자 동시 호출 독점을 차단한다")
    void resilience4j4xxIsolationNoVictimTaintAndPerUserFairness() throws Exception {
        String userAToken = signupAndLogin("fairA@finguard.ai", "FairPass123!", "공정성유저A");
        String userBToken = signupAndLogin("fairB@finguard.ai", "FairPass123!", "공정성유저B");

        long cardAId = connectCard(userAToken, CardCompany.CARD_A, "fair-a-card-1", "A카드");
        long cardBId = connectCard(userBToken, CardCompany.CARD_A, "fair-b-card-1", "B카드");

        // 1. 외부 400 오류가 6회 연속 발생해도 전역 cardA CircuitBreaker는 CLOSED 유지 (실패 0건)
        TX_MODE.set(TxMode.HTTP_400_CLIENT_ERROR);
        for (int i = 0; i < 6; i++) {
            mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardAId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken))
                    .andExpect(status().isBadGateway())
                    .andExpect(jsonPath("$.error.code").value("CARD_EXTERNAL_API_ERROR"));
        }
        CircuitBreaker cbA = circuitBreakerRegistry.circuitBreaker("cardA");
        assertThat(cbA.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(cbA.getMetrics().getNumberOfFailedCalls()).isZero();

        // 2. 서킷 OPEN 상태에서 정상 사용자 B가 동기화 호출 시 503 반환하지만 B의 카드 상태는 SYNC_FAILED로 오염되지 않음
        cbA.transitionToOpenState();
        mockMvc.perform(post("/api/v1/cards/connections/{id}/sync", cardBId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userBToken))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("CARD_CIRCUIT_OPEN"));
        assertThat(cardConnectionRepository.findById(cardBId).orElseThrow().getStatus())
                .isEqualTo(CardConnectionStatus.ACTIVE);
        cbA.reset();

        // 3. 사용자별 동시 호출 상한(2): User A가 2개 느린 검증 호출 점유 중 3번째 호출은 429 차단, User B는 정상 201 통과
        CountDownLatch twoEntered = new CountDownLatch(2);
        CountDownLatch releaseVerify = new CountDownLatch(1);
        VERIFY_SLOW_TOKEN_PREFIX.set("slow-a-");
        VERIFY_ENTERED_LATCH.set(twoEntered);
        VERIFY_RELEASE_LATCH.set(releaseVerify);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<MvcResult> slow1 = pool.submit(() -> mockMvc.perform(post("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new ConnectCardRequest(CardCompany.CARD_A, "slow-a-1", "느린카드1"))))
                .andReturn());
        Future<MvcResult> slow2 = pool.submit(() -> mockMvc.perform(post("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new ConnectCardRequest(CardCompany.CARD_A, "slow-a-2", "느린카드2"))))
                .andReturn());

        assertThat(twoEntered.await(5, TimeUnit.SECONDS)).isTrue();

        // User A의 3번째 동시 호출 -> 429 CARD_USER_CONCURRENCY_LIMIT
        mockMvc.perform(post("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userAToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new ConnectCardRequest(CardCompany.CARD_A, "fast-a-3", "초과카드3"))))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value("CARD_USER_CONCURRENCY_LIMIT"));

        // 동일 시점에 User B의 카드 연동 호출 -> User A에 의해 기아 상태가 되지 않고 정상 201 성공
        mockMvc.perform(post("/api/v1/cards/connections")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userBToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new ConnectCardRequest(CardCompany.CARD_A, "fast-b-2", "정상타사용자카드"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("ACTIVE"));

        releaseVerify.countDown();
        assertThat(slow1.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(201);
        assertThat(slow2.get(10, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(201);
        pool.shutdownNow();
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
            server.setExecutor(Executors.newFixedThreadPool(16));

            server.createContext("/mock/card-a/cards/verify", exchange -> {
                String token = exchange.getRequestHeaders().getFirst("X-Card-Token");
                String slowPrefix = VERIFY_SLOW_TOKEN_PREFIX.get();
                if (slowPrefix != null && token != null && token.startsWith(slowPrefix)) {
                    CountDownLatch entered = VERIFY_ENTERED_LATCH.get();
                    if (entered != null) {
                        entered.countDown();
                    }
                    CountDownLatch release = VERIFY_RELEASE_LATCH.get();
                    if (release != null) {
                        try {
                            release.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
                writeJson(exchange, 200, Map.of(
                        "valid", true,
                        "cardCompany", "CARD_A",
                        "cardName", "Hardening A카드",
                        "maskedCardNumber", "1234-****-****-5678"
                ));
            });

            server.createContext("/mock/card-a/transactions", exchange -> {
                int reqIdx = TX_REQUEST_COUNT.incrementAndGet();
                CountDownLatch entered = TX_ENTERED_LATCH.get();
                if (entered != null) {
                    entered.countDown();
                }
                CountDownLatch release = TX_RELEASE_LATCH.get();
                if (release != null) {
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                }

                Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
                String cursor = query.get("cursor");
                if (cursor != null) {
                    RECEIVED_CURSORS.add(cursor);
                }

                switch (TX_MODE.get()) {
                    case HTTP_400_CLIENT_ERROR -> {
                        writeJson(exchange, 400, Map.of("code", "BAD_REQUEST", "message", "invalid filter"));
                    }
                    case CURSOR_TEMPLATE_AND_CYCLE -> {
                        if (cursor == null) {
                            writeJson(exchange, 200, Map.of(
                                    "items", List.of(cardATx("CYC-1", "가맹점1", 1000L, "2026-12-01T01:00:00Z")),
                                    "nextCursor", "{1}",
                                    "hasNext", true
                            ));
                        } else if ("{1}".equals(cursor)) {
                            writeJson(exchange, 200, Map.of(
                                    "items", List.of(cardATx("CYC-2", "가맹점2", 2000L, "2026-12-01T02:00:00Z")),
                                    "nextCursor", "cur-b",
                                    "hasNext", true
                            ));
                        } else {
                            // 2-step cycle back to "{1}"
                            writeJson(exchange, 200, Map.of(
                                    "items", List.of(cardATx("CYC-3", "가맹점3", 3000L, "2026-12-01T03:00:00Z")),
                                    "nextCursor", "{1}",
                                    "hasNext", true
                            ));
                        }
                    }
                    case POISON_PILL -> {
                        Map<String, Object> nullDateTx = new HashMap<>(cardATx("POISON-1", "정상명", 1000L, "2026-12-01T01:00:00Z"));
                        nullDateTx.put("approvedAt", null);
                        Map<String, Object> negativeAmtTx = cardATx("POISON-2", "음수결제", -500L, "2026-12-01T02:00:00Z");
                        Map<String, Object> tooLongMerchantTx = cardATx("POISON-3", "가".repeat(120), 2000L, "2026-12-01T03:00:00Z");
                        Map<String, Object> validTx = cardATx("VALID-TX-001", "정상가맹점", 9500L, "2026-12-01T04:00:00Z");
                        writeJson(exchange, 200, Map.of(
                                "items", List.of(nullDateTx, negativeAmtTx, tooLongMerchantTx, validTx),
                                "nextCursor", "",
                                "hasNext", false
                        ));
                    }
                    case EXCESSIVE_ITEMS -> {
                        List<Map<String, Object>> pageItems = new ArrayList<>();
                        for (int i = 0; i < 4; i++) {
                            pageItems.add(cardATx("EXC-" + reqIdx + "-" + i, "대량가맹점", 1000L, "2026-12-01T01:00:00Z"));
                        }
                        writeJson(exchange, 200, Map.of(
                                "items", pageItems,
                                "nextCursor", "page-" + reqIdx,
                                "hasNext", true
                        ));
                    }
                    default -> {
                        writeJson(exchange, 200, Map.of(
                                "items", List.of(cardATx("NORM-1", "정상카페", 4500L, "2026-12-01T05:00:00Z")),
                                "nextCursor", "",
                                "hasNext", false
                        ));
                    }
                }
            });

            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException("테스트용 Mock HTTP 서버 기동 실패", ex);
        }
    }

    private static Map<String, Object> cardATx(String txId, String merchantName, long amount, String approvedAt) {
        return Map.of(
                "txId", txId,
                "merchantName", merchantName,
                "category", "FOOD",
                "amount", amount,
                "currency", "KRW",
                "status", "APPROVED",
                "approvedAt", approvedAt
        );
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
}
