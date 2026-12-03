package com.finguard.coreapi.domain.auth.dto;

/**
 * JWT Access/Refresh 토큰 발급 응답 DTO.
 */
public record TokenResponse(
        String tokenType,
        String accessToken,
        String refreshToken,
        long expiresInSeconds
) {
    public static TokenResponse of(String accessToken, String refreshToken, long expiresInSeconds) {
        return new TokenResponse("Bearer", accessToken, refreshToken, expiresInSeconds);
    }
}
