package com.finguard.mockcard.controller;

import com.finguard.mockcard.domain.MockCardAccount;
import com.finguard.mockcard.domain.MockCardCompany;
import com.finguard.mockcard.dto.CardBDtos.CardBApprovalItem;
import com.finguard.mockcard.dto.CardBDtos.CardBApprovalsResponse;
import com.finguard.mockcard.dto.CardBDtos.CardBCheckResponse;
import com.finguard.mockcard.service.MockCardService;
import com.finguard.mockcard.service.MockCardService.OffsetPageResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 외부 Mock 카드사 B API 컨트롤러 (오프셋 페이지 조회 스펙).
 */
@Tag(name = "Mock Card B", description = "카드사 B 연동 확인 및 페이지 기반 승인내역 조회 API")
@RestController
@RequestMapping("/mock/card-b")
@RequiredArgsConstructor
public class CardBController {

    private static final String CARD_TOKEN_HEADER = "X-Card-Token";

    private final MockCardService mockCardService;

    @Operation(summary = "카드사 B 카드 토큰 확인", description = "X-Card-Token 헤더를 확인하고 마스킹 번호를 반환합니다.")
    @PostMapping("/auth/check")
    public ResponseEntity<CardBCheckResponse> checkCard(
            @RequestHeader(CARD_TOKEN_HEADER) String cardToken
    ) {
        MockCardAccount account = mockCardService.verifyCard(MockCardCompany.CARD_B, cardToken);
        return ResponseEntity.ok(CardBCheckResponse.from(account));
    }

    @Operation(summary = "카드사 B 승인내역 조회 (페이지 페이징)", description = "기간(since/until) 및 페이지(page/limit) 기준으로 승인내역을 조회합니다.")
    @GetMapping("/approvals")
    public ResponseEntity<CardBApprovalsResponse> getApprovals(
            @RequestHeader(CARD_TOKEN_HEADER) String cardToken,
            @RequestParam(required = false) Instant since,
            @RequestParam(required = false) Instant until,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int limit
    ) {
        OffsetPageResult result = mockCardService.getTransactionsByPage(
                MockCardCompany.CARD_B,
                cardToken,
                since,
                until,
                page,
                limit
        );
        List<CardBApprovalItem> items = result.items().stream()
                .map(CardBApprovalItem::from)
                .toList();
        return ResponseEntity.ok(new CardBApprovalsResponse(
                items,
                result.page(),
                result.limit(),
                result.totalCount(),
                result.hasMore()
        ));
    }
}
