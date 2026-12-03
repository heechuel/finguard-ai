package com.finguard.mockcard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finguard.mockcard.domain.MockCardCompany;
import com.finguard.mockcard.dto.AdminDtos.AddMockTransactionsRequest;
import com.finguard.mockcard.dto.AdminDtos.CreateMockCardRequest;
import com.finguard.mockcard.dto.AdminDtos.FaultPolicyRequest;
import com.finguard.mockcard.dto.AdminDtos.MockTransactionInput;
import com.finguard.mockcard.store.InMemoryCardStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Mock 카드사 A/B 이질적 API, 관리자 시드/거래 주입 및 장애 시뮬레이션 MockMvc 통합 테스트.
 */
@SpringBootTest
@AutoConfigureMockMvc
class MockCardServerTest {

    private static final String CARD_TOKEN_HEADER = "X-Card-Token";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private InMemoryCardStore store;

    @BeforeEach
    void setUp() {
        store.initializeDefaults();
    }

    @Test
    @DisplayName("카드사 A: 토큰 검증 및 커서 기반 페이징으로 기본 시드 12건을 누락·중복 없이 전량 조회한다")
    void cardAVerifyAndCursorPagination() throws Exception {
        mockMvc.perform(post("/mock/card-a/cards/verify")
                        .header(CARD_TOKEN_HEADER, InMemoryCardStore.SEED_CARD_A_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.cardCompany").value("CARD_A"))
                .andExpect(jsonPath("$.cardName").value("A카드 플러스"))
                .andExpect(jsonPath("$.maskedCardNumber").value("1234-****-****-5678"));

        List<String> collectedIds = new ArrayList<>();
        String cursor = null;
        boolean hasNext = true;
        int pageCount = 0;

        while (hasNext) {
            var requestBuilder = get("/mock/card-a/transactions")
                    .header(CARD_TOKEN_HEADER, InMemoryCardStore.SEED_CARD_A_TOKEN)
                    .param("size", "5");
            if (cursor != null) {
                requestBuilder.param("cursor", cursor);
            }

            MvcResult result = mockMvc.perform(requestBuilder)
                    .andExpect(status().isOk())
                    .andReturn();

            JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
            for (JsonNode item : body.path("items")) {
                collectedIds.add(item.path("txId").asText());
            }
            hasNext = body.path("hasNext").asBoolean();
            cursor = body.path("nextCursor").isNull() ? null : body.path("nextCursor").asText();
            pageCount++;
        }

        assertThat(pageCount).isEqualTo(3);
        assertThat(collectedIds).hasSize(12);
        assertThat(collectedIds).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("카드사 B: 토큰 확인 및 오프셋(page/limit) 페이징으로 기본 시드 8건을 전량 조회한다")
    void cardBCheckAndOffsetPagination() throws Exception {
        mockMvc.perform(post("/mock/card-b/auth/check")
                        .header(CARD_TOKEN_HEADER, InMemoryCardStore.SEED_CARD_B_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resultCode").value("OK"))
                .andExpect(jsonPath("$.issuer").value("CARD_B"))
                .andExpect(jsonPath("$.productName").value("B카드 스마트"))
                .andExpect(jsonPath("$.maskedNo").value("5678-****-****-9012"));

        List<String> collectedApprovalNos = new ArrayList<>();
        int page = 0;
        boolean hasMore = true;

        while (hasMore) {
            MvcResult result = mockMvc.perform(get("/mock/card-b/approvals")
                            .header(CARD_TOKEN_HEADER, InMemoryCardStore.SEED_CARD_B_TOKEN)
                            .param("page", String.valueOf(page))
                            .param("limit", "3"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.totalCount").value(8))
                    .andReturn();

            JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
            for (JsonNode item : body.path("approvals")) {
                collectedApprovalNos.add(item.path("approvalNo").asText());
            }
            hasMore = body.path("hasMore").asBoolean();
            page++;
        }

        assertThat(page).isEqualTo(3);
        assertThat(collectedApprovalNos).hasSize(8);
        assertThat(collectedApprovalNos).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("인증 헤더 누락 또는 미등록 카드 토큰 요청 시 401 오류를 반환한다")
    void missingOrInvalidCardTokenReturnsUnauthorized() throws Exception {
        mockMvc.perform(post("/mock/card-a/cards/verify"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MOCK_TOKEN_REQUIRED"));

        mockMvc.perform(post("/mock/card-b/auth/check")
                        .header(CARD_TOKEN_HEADER, "unknown-token-999"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("MOCK_INVALID_TOKEN"));
    }

    @Test
    @DisplayName("관리자 API: 동적 카드/시드 생성, 거래 추가 및 카드사별 강제 장애 주입·초기화가 동작한다")
    void adminSeedAppendAndFaultInjectionLifecycle() throws Exception {
        String dynamicToken = "dynamic-secret-card-a-token";

        // 1. 동적 카드 등록 + 시드 3건 생성 (응답에 토큰 평문 미노출 검증)
        CreateMockCardRequest createRequest = new CreateMockCardRequest(
                MockCardCompany.CARD_A,
                dynamicToken,
                "테스트 법인카드",
                "9999-****-****-1111",
                3
        );
        MvcResult createResult = mockMvc.perform(post("/mock/admin/cards")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createRequest)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.cardCompany").value("CARD_A"))
                .andExpect(jsonPath("$.cardName").value("테스트 법인카드"))
                .andExpect(jsonPath("$.seededTransactionCount").value(3))
                .andReturn();

        assertThat(createResult.getResponse().getContentAsString()).doesNotContain(dynamicToken);

        // 2. 기존 동적 카드에 거래 1건 추가
        AddMockTransactionsRequest appendRequest = new AddMockTransactionsRequest(
                MockCardCompany.CARD_A,
                List.of(new MockTransactionInput(
                        "CA-CUSTOM-0001",
                        "테스트 가맹점",
                        "FOOD",
                        15_000L,
                        null,
                        "APPROVED",
                        Instant.parse("2026-12-03T12:00:00Z")
                ))
        );
        mockMvc.perform(post("/mock/admin/transactions")
                        .header(CARD_TOKEN_HEADER, dynamicToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(appendRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.appendedCount").value(1));

        // 3. 총 4건 조회 확인 (시드 3건 + 추가 1건)
        mockMvc.perform(get("/mock/card-a/transactions")
                        .header(CARD_TOKEN_HEADER, dynamicToken)
                        .param("size", "10"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(4));

        // 4. 카드사 A에 강제 503 장애 주입 → 카드사 A만 실패하고 카드사 B는 정상 유지
        FaultPolicyRequest faultRequest = new FaultPolicyRequest(0L, 0.0, 503);
        mockMvc.perform(put("/mock/admin/faults/CARD_A")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(faultRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cardCompany").value("CARD_A"))
                .andExpect(jsonPath("$.forceStatusCode").value(503));

        mockMvc.perform(post("/mock/card-a/cards/verify")
                        .header(CARD_TOKEN_HEADER, dynamicToken))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("MOCK_FORCED_FAILURE"));

        mockMvc.perform(post("/mock/card-b/auth/check")
                        .header(CARD_TOKEN_HEADER, InMemoryCardStore.SEED_CARD_B_TOKEN))
                .andExpect(status().isOk());

        // 5. 정책 목록 조회 및 초기화 후 카드사 A 정상 복구 확인
        mockMvc.perform(get("/mock/admin/faults"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        mockMvc.perform(delete("/mock/admin/faults"))
                .andExpect(status().isNoContent());

        mockMvc.perform(post("/mock/card-a/cards/verify")
                        .header(CARD_TOKEN_HEADER, dynamicToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true));
    }
}
