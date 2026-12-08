package com.finguard.coreapi.domain.alert.dto;

import java.util.List;

/**
 * 이상거래 탐지 및 예산 초과 평가 실행 결과 응답 DTO.
 */
public record AlertAnalysisResponse(
        String analyzedMonth,
        int analyzedTransactionCount,
        int createdAnomalyAlertCount,
        int createdBudgetAlertCount,
        List<AlertResponse> createdAlerts
) {
}
