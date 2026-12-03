package com.finguard.mockcard.domain;

/**
 * 인메모리 저장소에 보관되는 Mock 카드 계정 메타데이터.
 * 보안 규칙 준수를 위해 토큰 평문 필드는 포함하지 않고 저장소 키로만 참조한다.
 */
public record MockCardAccount(
        MockCardCompany cardCompany,
        String cardName,
        String maskedCardNumber,
        boolean active
) {
}
