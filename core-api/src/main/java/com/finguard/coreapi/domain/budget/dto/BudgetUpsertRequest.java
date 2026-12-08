package com.finguard.coreapi.domain.budget.dto;

import com.finguard.coreapi.domain.budget.entity.BudgetCategory;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * 월별·카테고리별 예산 생성 및 수정(Upsert) 요청 DTO.
 */
public record BudgetUpsertRequest(
        @NotBlank(message = "예산 대상 월은 필수입니다.")
        @Pattern(regexp = "^\\d{4}-(0[1-9]|1[0-2])$", message = "예산 대상 월은 YYYY-MM 형식이어야 합니다.")
        String budgetMonth,

        @NotNull(message = "예산 카테고리는 필수입니다.")
        BudgetCategory category,

        @Min(value = 1, message = "예산 한도는 1원 이상이어야 합니다.")
        long limitAmount,

        @Min(value = 1, message = "알림 임계치는 1% 이상이어야 합니다.")
        @Max(value = 100, message = "알림 임계치는 100% 이하이어야 합니다.")
        Integer alertThresholdPercent
) {
    public int resolvedThresholdPercent() {
        return alertThresholdPercent == null ? 80 : alertThresholdPercent;
    }
}
