package com.finguard.coreapi.domain.auth.dto;

import com.finguard.coreapi.global.validation.MaxUtf8Bytes;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;

/**
 * 로그인 요청 DTO.
 */
public record LoginRequest(
        @NotBlank(message = "이메일은 필수입니다.")
        @Email(message = "올바른 이메일 형식이어야 합니다.")
        String email,

        @NotBlank(message = "비밀번호는 필수입니다.")
        @MaxUtf8Bytes(max = 72, message = "비밀번호는 UTF-8 기준 72바이트 이하이어야 합니다.")
        String password
) {
}
