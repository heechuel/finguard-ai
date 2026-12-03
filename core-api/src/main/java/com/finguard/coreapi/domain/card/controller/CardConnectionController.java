package com.finguard.coreapi.domain.card.controller;

import com.finguard.coreapi.domain.card.dto.CardConnectionResponse;
import com.finguard.coreapi.domain.card.dto.CardSyncResponse;
import com.finguard.coreapi.domain.card.dto.ConnectCardRequest;
import com.finguard.coreapi.domain.card.service.CardConnectionService;
import com.finguard.coreapi.domain.card.service.CardSyncService;
import com.finguard.coreapi.global.common.ApiResponse;
import com.finguard.coreapi.global.security.AuthenticatedUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 외부 카드 연동 관리 및 거래내역 증분 동기화 REST API 컨트롤러.
 */
@Tag(name = "Cards", description = "외부 카드사 연동 관리 및 거래내역 증분 동기화 API")
@RestController
@RequestMapping("/api/v1/cards/connections")
@RequiredArgsConstructor
public class CardConnectionController {

    private final CardConnectionService cardConnectionService;
    private final CardSyncService cardSyncService;

    @Operation(summary = "외부 카드 연동 등록", description = "외부 카드사에 토큰을 검증한 뒤 AES-256-GCM 암호화 저장하여 카드를 연동합니다.")
    @PostMapping
    public ResponseEntity<ApiResponse<CardConnectionResponse>> connectCard(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @Valid @RequestBody ConnectCardRequest request
    ) {
        CardConnectionResponse response = cardConnectionService.connectCard(authenticatedUser.userId(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(response));
    }

    @Operation(summary = "내 연동 카드 목록 조회", description = "인증된 사용자의 연동 카드 목록을 반환합니다. 카드 토큰은 응답에 포함되지 않습니다.")
    @GetMapping
    public ResponseEntity<ApiResponse<List<CardConnectionResponse>>> getMyCardConnections(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser
    ) {
        List<CardConnectionResponse> connections = cardConnectionService.getMyCardConnections(authenticatedUser.userId());
        return ResponseEntity.ok(ApiResponse.ok(connections));
    }

    @Operation(summary = "카드 연동 해지", description = "연동된 카드를 DISCONNECTED 상태로 전환합니다. 기존 거래내역은 보존됩니다.")
    @DeleteMapping("/{connectionId}")
    public ResponseEntity<ApiResponse<CardConnectionResponse>> disconnectCard(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @PathVariable Long connectionId
    ) {
        CardConnectionResponse response =
                cardConnectionService.disconnectCard(authenticatedUser.userId(), connectionId);
        return ResponseEntity.ok(ApiResponse.ok(response));
    }

    @Operation(summary = "카드 거래내역 증분 동기화", description = "마지막 동기화 시각 이후 거래내역을 외부 카드사에서 수집해 배치 적재합니다.")
    @PostMapping("/{connectionId}/sync")
    public ResponseEntity<ApiResponse<CardSyncResponse>> syncCardTransactions(
            @AuthenticationPrincipal AuthenticatedUser authenticatedUser,
            @PathVariable Long connectionId
    ) {
        CardSyncResponse response =
                cardSyncService.syncCardTransactions(authenticatedUser.userId(), connectionId);
        return ResponseEntity.ok(ApiResponse.ok(response));
    }
}
