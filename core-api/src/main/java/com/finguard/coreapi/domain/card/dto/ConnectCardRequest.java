package com.finguard.coreapi.domain.card.dto;

import com.finguard.coreapi.domain.card.entity.CardCompany;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 외부 카드 연동 요청 DTO.
 * {@code cardToken} 평문은 로그나 응답에 절대 노출하지 않으며 암호화 저장에만 사용한다.
 */
public record ConnectCardRequest(
        @NotNull(message = "카드사는 필수입니다.")
        CardCompany cardCompany,

        @NotBlank(message = "카드 식별 토큰은 필수입니다.")
        @Size(max = 200, message = "카드 식별 토큰 길이가 유효하지 않습니다.")
        String cardToken,

        @Size(max = 50, message = "카드 별칭은 50자 이하로 입력해주세요.")
        String cardAlias
) {
}
