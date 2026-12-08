package com.finguard.coreapi.domain.budget.dto;

import com.finguard.coreapi.domain.budget.entity.Budget;
import com.finguard.coreapi.domain.budget.entity.BudgetCategory;

/**
 * 예산 설정 및 해당 월 실제 승인 지출 대비 진행 현황 응답 DTO.
 */
public record BudgetStatusResponse(
        Long budgetId,
        String budgetMonth,
        BudgetCategory category,
        long limitAmount,
        int alertThresholdPercent,
        long spentAmount,
        long remainingAmount,
        double usagePercent,
        BudgetUsageStatus usageStatus
) {
    public static BudgetStatusResponse of(Budget budget, long spentAmount) {
        long limit = budget.getLimitAmount();
        long remaining = Math.max(0L, limit - spentAmount);
        double usagePercent = limit <= 0L ? 0.0 : Math.round((spentAmount * 1000.0) / limit) / 10.0;
        BudgetUsageStatus status = evaluateStatus(spentAmount, limit, budget.getAlertThresholdPercent());
        return new BudgetStatusResponse(
                budget.getId(),
                budget.getBudgetMonth(),
                budget.getCategory(),
                limit,
                budget.getAlertThresholdPercent(),
                spentAmount,
                remaining,
                usagePercent,
                status
        );
    }

    public static BudgetUsageStatus evaluateStatus(long spentAmount, long limitAmount, int thresholdPercent) {
        if (spentAmount >= limitAmount) {
            return BudgetUsageStatus.EXCEEDED;
        }
        if (spentAmount * 100L >= limitAmount * thresholdPercent) {
            return BudgetUsageStatus.WARNING;
        }
        return BudgetUsageStatus.NORMAL;
    }
}
