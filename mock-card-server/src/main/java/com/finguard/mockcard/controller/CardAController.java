package com.finguard.mockcard.controller;

import com.finguard.mockcard.domain.MockCardAccount;
import com.finguard.mockcard.domain.MockCardCompany;
import com.finguard.mockcard.dto.CardADtos.CardATransactionItem;
import com.finguard.mockcard.dto.CardADtos.CardATransactionsResponse;
import com.finguard.mockcard.dto.CardADtos.CardAVerifyResponse;
import com.finguard.mockcard.service.MockCardService;
import com.finguard.mockcard.service.MockCardService.CursorPageResult;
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
 * 외부 Mock 카드사 A API 컨트롤러 (커서 기반 페이징 스펙).
 * 카드 식별 토큰은 URL 로그 유출을 막기 위해 반드시 {@code X-Card-Token} 헤더로만 전달받는다.
 */
@Tag(name = "Mock Card A", description = "카드사 A 연동 검증 및 커서 기반 거래내역 조회 API")
@RestController
@RequestMapping("/mock/card-a")
@RequiredArgsConstructor
public class CardAController {

    private static final String CARD_TOKEN_HEADER = "X-Card-Token";

    private final MockCardService mockCardService;

    @Operation(summary = "카드사 A 카드 토큰 유효성 검증", description = "X-Card-Token 헤더를 검증하고 마스킹 카드 정보를 반환합니다.")
    @PostMapping("/cards/verify")
    public ResponseEntity<CardAVerifyResponse> verifyCard(
            @RequestHeader(CARD_TOKEN_HEADER) String cardToken
    ) {
        MockCardAccount account = mockCardService.verifyCard(MockCardCompany.CARD_A, cardToken);
        return ResponseEntity.ok(CardAVerifyResponse.from(account));
    }

    @Operation(summary = "카드사 A 거래내역 조회 (커서 페이징)", description = "기간(from/to) 및 커서 기준으로 최신순 거래내역을 조회합니다.")
    @GetMapping("/transactions")
    public ResponseEntity<CardATransactionsResponse> getTransactions(
            @RequestHeader(CARD_TOKEN_HEADER) String cardToken,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int size
    ) {
        CursorPageResult result = mockCardService.getTransactionsByCursor(
                MockCardCompany.CARD_A,
                cardToken,
                from,
                to,
                cursor,
                size
        );
        List<CardATransactionItem> items = result.items().stream()
                .map(CardATransactionItem::from)
                .toList();
        return ResponseEntity.ok(new CardATransactionsResponse(items, result.nextCursor(), result.hasNext()));
    }
}
