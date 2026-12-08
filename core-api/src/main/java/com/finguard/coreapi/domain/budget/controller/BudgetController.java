package com.finguard.coreapi.domain.budget.controller;

import com.finguard.coreapi.domain.budget.dto.BudgetStatusResponse;
import com.finguard.coreapi.domain.budget.dto.BudgetUpsertRequest;
import com.finguard.coreapi.domain.budget.service.BudgetService;
import com.finguard.coreapi.global.common.ApiResponse;
import com.finguard.coreapi.global.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 월별·카테고리별 지출 예산 설정 및 실지출 대비 진행 현황 API 컨트롤러.
 */
@Tag(name = "Budgets", description = "월별·카테고리별 지출 예산 관리 및 지출 진행률 조회 API")
@RestController
@RequestMapping("/api/v1/budgets")
@RequiredArgsConstructor
public class BudgetController {

    private final BudgetService budgetService;

    @Operation(summary = "월별 예산 등록/수정 (Upsert)", description = "동일 월·카테고리 예산이 없으면 생성하고, 있으면 한도·임계치를 갱신합니다.")
    @PutMapping
    public ResponseEntity<ApiResponse<BudgetStatusResponse>> upsertBudget(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @Valid @RequestBody BudgetUpsertRequest request
    ) {
        BudgetStatusResponse response = budgetService.upsertBudget(authenticatedUser.userId(), request);
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @Operation(summary = "월별 예산 및 지출 진행 현황 조회", description = "지정 월(YYYY-MM)의 모든 예산과 실제 승인 지출 대비 사용률·경고/초과 상태를 조회합니다.")
    @GetMapping
    public ResponseEntity<ApiResponse<List<BudgetStatusResponse>>> getMonthlyBudgets(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @RequestParam String month
    ) {
        List<BudgetStatusResponse> budgets = budgetService.getMonthlyBudgets(authenticatedUser.userId(), month);
        return ResponseEntity.ok(ApiResponse.ok(budgets));
    }

    @Operation(summary = "예산 삭제", description = "본인이 설정한 월별 예산을 삭제합니다.")
    @DeleteMapping("/{budgetId}")
    public ResponseEntity<ApiResponse<Void>> deleteBudget(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @PathVariable Long budgetId
    ) {
        budgetService.deleteBudget(authenticatedUser.userId(), budgetId);
        return ResponseEntity.ok(ApiResponse.ok());
    }
}
