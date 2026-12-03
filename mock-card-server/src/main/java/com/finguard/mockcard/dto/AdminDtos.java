package com.finguard.mockcard.dto;

import com.finguard.mockcard.domain.FaultInjectionPolicy;
import com.finguard.mockcard.domain.MockCardCompany;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;

/**
 * 테스트 시드 및 장애 주입 제어용 관리자 DTO 모음.
 */
public final class AdminDtos {

    private AdminDtos() {
    }

    public record CreateMockCardRequest(
            @NotNull MockCardCompany cardCompany,
            @NotBlank String cardToken,
            @NotBlank String cardName,
            @NotBlank String maskedCardNumber,
            @Min(0) @Max(50_000) int seedCount
    ) {
    }

    public record CreateMockCardResponse(
            MockCardCompany cardCompany,
            String cardName,
            String maskedCardNumber,
            int seededTransactionCount
    ) {
    }

    public record AddMockTransactionsRequest(
            @NotNull MockCardCompany cardCompany,
            @NotEmpty @Valid List<MockTransactionInput> transactions
    ) {
    }

    public record MockTransactionInput(
            @NotBlank String externalTxId,
            @NotBlank String merchantName,
            @NotBlank String category,
            @Min(0) long amount,
            String currency,
            @NotBlank String status,
            @NotNull Instant transactedAt
    ) {
    }

    public record AppendTransactionsResponse(
            MockCardCompany cardCompany,
            int appendedCount
    ) {
    }

    public record FaultPolicyRequest(
            @Min(0) @Max(60_000) long delayMs,
            @DecimalMin("0.0") @DecimalMax("1.0") double failureRate,
            Integer forceStatusCode
    ) {
        public FaultInjectionPolicy toPolicy() {
            return new FaultInjectionPolicy(delayMs, failureRate, forceStatusCode);
        }
    }

    public record FaultPolicyResponse(
            MockCardCompany cardCompany,
            long delayMs,
            double failureRate,
            Integer forceStatusCode
    ) {
        public static FaultPolicyResponse of(MockCardCompany company, FaultInjectionPolicy policy) {
            return new FaultPolicyResponse(
                    company,
                    policy.delayMs(),
                    policy.failureRate(),
                    policy.forceStatusCode()
            );
        }
    }
}
