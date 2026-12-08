package com.finguard.coreapi.domain.alert.dto;

import jakarta.validation.constraints.Pattern;
import java.time.Instant;

/**
 * 이상거래 탐지 및 예산 경고 수동 분석 요청 DTO.
 */
public record AlertAnalysisRequest(
        @Pattern(regexp = "^\\d{4}-(0[1-9]|1[0-2])$", message = "분석 대상 월은 YYYY-MM 형식이어야 합니다.")
        String month,
        Instant from,
        Instant to
) {
}
