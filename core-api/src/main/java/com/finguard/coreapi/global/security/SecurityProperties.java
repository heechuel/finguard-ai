package com.finguard.coreapi.global.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * {@code application.yml}의 {@code finguard.security.*} 설정 프로퍼티 바인딩.
 */
@Validated
@ConfigurationProperties(prefix = "finguard.security")
public record SecurityProperties(
        @NotBlank String jwtSecretKey,
        @Positive long accessTokenTtlMs,
        @Positive long refreshTokenTtlMs,
        @NotBlank String aesMasterKey
) {
}
