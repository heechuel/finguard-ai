package com.finguard.coreapi.domain.transaction.controller;

import com.finguard.coreapi.domain.transaction.dto.MonthlySpendingSummaryResponse;
import com.finguard.coreapi.domain.transaction.dto.PeriodCategorySummaryResponse;
import com.finguard.coreapi.domain.transaction.dto.TransactionCursorPageResponse;
import com.finguard.coreapi.domain.transaction.dto.TransactionPageResponse;
import com.finguard.coreapi.domain.transaction.dto.TransactionSearchCondition;
import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import com.finguard.coreapi.domain.transaction.service.TransactionQueryService;
import com.finguard.coreapi.global.common.ApiResponse;
import com.finguard.coreapi.global.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 거래내역 조회 및 월별·카테고리별 지출 집계 REST API 컨트롤러.
 */
@Tag(name = "Transactions", description = "거래내역 동적 필터 조회(Offset/Keyset) 및 월별·카테고리별 지출 집계 API")
@RestController
@RequestMapping("/api/v1/transactions")
@RequiredArgsConstructor
public class TransactionController {

    private final TransactionQueryService transactionQueryService;

    @Operation(
            summary = "거래내역 동적 필터 페이징 조회 (Offset)",
            description = "기간(UTC), 카테고리, 연동 카드, 거래 상태, 가맹점명, 금액 범위로 본인 거래내역을 최신순 페이징 조회합니다."
    )
    @GetMapping
    public ResponseEntity<ApiResponse<TransactionPageResponse>> searchTransactions(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) TransactionCategory category,
            @RequestParam(required = false) Long cardConnectionId,
            @RequestParam(required = false) TransactionStatus status,
            @RequestParam(required = false) String merchantKeyword,
            @RequestParam(required = false) Long minAmount,
            @RequestParam(required = false) Long maxAmount,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        TransactionSearchCondition condition = new TransactionSearchCondition(
                from,
                to,
                category,
                cardConnectionId,
                status,
                merchantKeyword,
                minAmount,
                maxAmount
        );
        TransactionPageResponse response =
                transactionQueryService.searchTransactions(authenticatedUser.userId(), condition, page, size);
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @Operation(
            summary = "거래내역 Keyset(No-Offset) 커서 페이징 조회",
            description = "복합 커서(cursorTransactedAt, cursorId)를 사용해 딥 페이지에서도 일정한 O(log N) 성능으로 거래내역을 조회합니다."
    )
    @GetMapping("/cursor")
    public ResponseEntity<ApiResponse<TransactionCursorPageResponse>> searchTransactionsByCursor(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(required = false) TransactionCategory category,
            @RequestParam(required = false) Long cardConnectionId,
            @RequestParam(required = false) TransactionStatus status,
            @RequestParam(required = false) String merchantKeyword,
            @RequestParam(required = false) Long minAmount,
            @RequestParam(required = false) Long maxAmount,
            @RequestParam(required = false) Instant cursorTransactedAt,
            @RequestParam(required = false) Long cursorId,
            @RequestParam(defaultValue = "20") int size
    ) {
        TransactionSearchCondition condition = new TransactionSearchCondition(
                from,
                to,
                category,
                cardConnectionId,
                status,
                merchantKeyword,
                minAmount,
                maxAmount
        );
        TransactionCursorPageResponse response = transactionQueryService.searchTransactionsByCursor(
                authenticatedUser.userId(),
                condition,
                cursorTransactedAt,
                cursorId,
                size
        );
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @Operation(
            summary = "월별·카테고리별 지출 집계 조회",
            description = "지정 월(YYYY-MM, UTC 기준)의 승인 지출 총액·건수, 취소 내역 및 카테고리별 합계·비중을 집계합니다."
    )
    @GetMapping("/summary/monthly")
    public ResponseEntity<ApiResponse<MonthlySpendingSummaryResponse>> getMonthlySummary(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @RequestParam String month
    ) {
        MonthlySpendingSummaryResponse response =
                transactionQueryService.getMonthlySummary(authenticatedUser.userId(), month);
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @Operation(
            summary = "임의 기간 카테고리별 지출 집계 조회",
            description = "지정 기간(from 이상, to 미만 UTC)의 승인 거래를 카테고리별로 집계합니다."
    )
    @GetMapping("/summary/categories")
    public ResponseEntity<ApiResponse<PeriodCategorySummaryResponse>> getPeriodCategorySummary(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @RequestParam Instant from,
            @RequestParam Instant to
    ) {
        PeriodCategorySummaryResponse response =
                transactionQueryService.getPeriodCategorySummary(authenticatedUser.userId(), from, to);
        return ResponseEntity.ok(ApiResponse.ok(response));
    }
}
