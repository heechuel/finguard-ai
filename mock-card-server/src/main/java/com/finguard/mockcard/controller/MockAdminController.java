package com.finguard.mockcard.controller;

import com.finguard.mockcard.domain.FaultInjectionPolicy;
import com.finguard.mockcard.domain.MockCardCompany;
import com.finguard.mockcard.domain.MockTransactionRecord;
import com.finguard.mockcard.dto.AdminDtos.AddMockTransactionsRequest;
import com.finguard.mockcard.dto.AdminDtos.AppendTransactionsResponse;
import com.finguard.mockcard.dto.AdminDtos.CreateMockCardRequest;
import com.finguard.mockcard.dto.AdminDtos.CreateMockCardResponse;
import com.finguard.mockcard.dto.AdminDtos.FaultPolicyRequest;
import com.finguard.mockcard.dto.AdminDtos.FaultPolicyResponse;
import com.finguard.mockcard.service.MockCardService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 테스트 시드 생성, 거래 주입, 장애/지연 정책 제어를 담당하는 Mock 관리자 API 컨트롤러.
 * 카드 식별 토큰 평문은 응답이나 로그에 절대 노출하지 않는다.
 */
@Tag(name = "Mock Admin", description = "테스트용 동적 시드 카드 생성, 거래 추가 및 장애/지연 정책 제어 API")
@RestController
@RequestMapping("/mock/admin")
@RequiredArgsConstructor
public class MockAdminController {

    private static final String CARD_TOKEN_HEADER = "X-Card-Token";
    private static final String DEFAULT_CURRENCY = "KRW";

    private final MockCardService mockCardService;

    @Operation(summary = "동적 Mock 카드 및 시드 거래 생성", description = "지정한 카드사에 새 테스트 카드와 N건의 시드 거래를 등록합니다.")
    @PostMapping("/cards")
    public ResponseEntity<CreateMockCardResponse> createMockCard(
            @Valid @RequestBody CreateMockCardRequest request
    ) {
        int seededCount = mockCardService.createMockCardWithSeed(
                request.cardCompany(),
                request.cardToken(),
                request.cardName(),
                request.maskedCardNumber(),
                request.seedCount()
        );
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(new CreateMockCardResponse(
                        request.cardCompany(),
                        request.cardName(),
                        request.maskedCardNumber(),
                        seededCount
                ));
    }

    @Operation(summary = "기존 Mock 카드에 거래내역 추가", description = "X-Card-Token 헤더로 지정한 카드에 신규 거래내역을 추가합니다.")
    @PostMapping("/transactions")
    public ResponseEntity<AppendTransactionsResponse> appendTransactions(
            @RequestHeader(CARD_TOKEN_HEADER) String cardToken,
            @Valid @RequestBody AddMockTransactionsRequest request
    ) {
        List<MockTransactionRecord> records = request.transactions().stream()
                .map(input -> new MockTransactionRecord(
                        input.externalTxId(),
                        input.merchantName(),
                        input.category(),
                        input.amount(),
                        (input.currency() == null || input.currency().isBlank()) ? DEFAULT_CURRENCY : input.currency(),
                        input.status(),
                        input.transactedAt()
                ))
                .toList();

        int appended = mockCardService.appendTransactions(request.cardCompany(), cardToken, records);
        return ResponseEntity.ok(new AppendTransactionsResponse(request.cardCompany(), appended));
    }

    @Operation(summary = "카드사별 장애/지연 정책 설정", description = "특정 카드사의 지연 시간(ms), 확률 장애율(0~1), 강제 HTTP 상태코드를 설정합니다.")
    @PutMapping("/faults/{cardCompany}")
    public ResponseEntity<FaultPolicyResponse> updateFaultPolicy(
            @PathVariable MockCardCompany cardCompany,
            @Valid @RequestBody FaultPolicyRequest request
    ) {
        FaultInjectionPolicy updated = mockCardService.updateFaultPolicy(cardCompany, request.toPolicy());
        return ResponseEntity.ok(FaultPolicyResponse.of(cardCompany, updated));
    }

    @Operation(summary = "전체 카드사 장애/지연 정책 조회", description = "현재 적용 중인 카드사별 장애/지연 시뮬레이션 정책을 조회합니다.")
    @GetMapping("/faults")
    public ResponseEntity<List<FaultPolicyResponse>> getFaultPolicies() {
        Map<MockCardCompany, FaultInjectionPolicy> policies = mockCardService.getFaultPolicies();
        List<FaultPolicyResponse> response = policies.entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().name()))
                .map(entry -> FaultPolicyResponse.of(entry.getKey(), entry.getValue()))
                .toList();
        return ResponseEntity.ok(response);
    }

    @Operation(summary = "전체 카드사 장애/지연 정책 초기화", description = "모든 카드사의 장애/지연 정책을 정상 상태(0ms, 0%, 강제오류 없음)로 초기화합니다.")
    @DeleteMapping("/faults")
    public ResponseEntity<Void> resetFaultPolicies() {
        mockCardService.resetFaultPolicies();
        return ResponseEntity.noContent().build();
    }
}
