package com.finguard.coreapi.domain.alert.controller;

import com.finguard.coreapi.domain.alert.dto.AlertAnalysisRequest;
import com.finguard.coreapi.domain.alert.dto.AlertAnalysisResponse;
import com.finguard.coreapi.domain.alert.dto.AlertPageResponse;
import com.finguard.coreapi.domain.alert.dto.AlertResponse;
import com.finguard.coreapi.domain.alert.entity.AlertStatus;
import com.finguard.coreapi.domain.alert.service.AlertDetectionService;
import com.finguard.coreapi.domain.alert.service.AlertService;
import com.finguard.coreapi.global.common.ApiResponse;
import com.finguard.coreapi.global.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 이상거래 탐지·예산 경고 알림 조회 및 수동 분석 트리거 REST API 컨트롤러.
 */
@Tag(name = "Alerts", description = "이상거래 탐지·예산 경고 알림 조회, 상태 변경 및 분석 실행 API")
@RestController
@RequestMapping("/api/v1/alerts")
@RequiredArgsConstructor
public class AlertController {

    private final AlertService alertService;
    private final AlertDetectionService alertDetectionService;

    @Operation(summary = "내 알림 목록 조회", description = "상태(UNREAD/READ/DISMISSED)별 또는 전체 알림 목록을 최신순으로 페이징 조회합니다.")
    @GetMapping
    public ResponseEntity<ApiResponse<AlertPageResponse>> getMyAlerts(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @RequestParam(required = false) AlertStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        AlertPageResponse response = alertService.getMyAlerts(authenticatedUser.userId(), status, page, size);
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @Operation(summary = "알림 읽음 처리", description = "지정 알림을 READ 상태로 변경하고 확인 시각을 기록합니다.")
    @PatchMapping("/{alertId}/read")
    public ResponseEntity<ApiResponse<AlertResponse>> markAsRead(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @PathVariable Long alertId
    ) {
        AlertResponse response = alertService.markAsRead(authenticatedUser.userId(), alertId);
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @Operation(summary = "알림 무시 처리", description = "지정 알림을 DISMISSED 상태로 변경합니다.")
    @PatchMapping("/{alertId}/dismiss")
    public ResponseEntity<ApiResponse<AlertResponse>> dismiss(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @PathVariable Long alertId
    ) {
        AlertResponse response = alertService.dismiss(authenticatedUser.userId(), alertId);
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @Operation(
            summary = "이상거래 탐지 및 예산 경고 분석 실행",
            description = "지정 월/구간의 승인 거래를 분석해 이상거래(고액·반복·심야) 및 예산 경고/초과 알림을 생성하고 비동기 발송을 큐잉합니다."
    )
    @PostMapping("/analyze")
    public ResponseEntity<ApiResponse<AlertAnalysisResponse>> analyze(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @Valid @RequestBody(required = false) AlertAnalysisRequest request
    ) {
        String month = request != null ? request.month() : null;
        var from = request != null ? request.from() : null;
        var to = request != null ? request.to() : null;

        AlertAnalysisResponse response =
                alertDetectionService.analyzeUserSpending(authenticatedUser.userId(), month, from, to);
        return ResponseEntity.ok(ApiResponse.ok(response));
    }
}
