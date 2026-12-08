package com.finguard.coreapi.global.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.finguard.coreapi.domain.user.entity.UserRole;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import java.util.Base64;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class JwtTokenProviderTest {

    private static final String TEST_32BYTE_KEY =
            Base64.getEncoder().encodeToString("fedcba9876543210fedcba9876543210".getBytes());

    @Test
    @DisplayName("Access/Refresh 토큰 생성 및 파싱이 정상 동작한다")
    void createAndParseTokens() {
        JwtTokenProvider provider = new JwtTokenProvider(
                new SecurityProperties(TEST_32BYTE_KEY, 60_000L, 120_000L, TEST_32BYTE_KEY)
        );

        long issuedAtMs = System.currentTimeMillis();
        String accessToken = provider.createAccessToken(42L, "user@finguard.ai", UserRole.USER, issuedAtMs);
        String refreshToken = provider.createRefreshToken(42L);

        AuthenticatedUser principal = provider.parseAccessToken(accessToken);
        JwtTokenProvider.AccessTokenClaims details = provider.parseAccessTokenDetails(accessToken);
        Long refreshUserId = provider.parseRefreshTokenUserId(refreshToken);

        assertThat(principal.userId()).isEqualTo(42L);
        assertThat(principal.email()).isEqualTo("user@finguard.ai");
        assertThat(principal.role()).isEqualTo(UserRole.USER);
        assertThat(details.jti()).isNotBlank();
        assertThat(details.issuedAtMs()).isEqualTo(issuedAtMs);
        assertThat(details.expiresAt()).isNotNull();
        assertThat(refreshUserId).isEqualTo(42L);
    }

    @Test
    @DisplayName("Refresh 토큰을 Access 용도로 사용하거나 반대 혼용 시 INVALID_TOKEN 예외가 발생한다")
    void tokenConfusionIsBlocked() {
        JwtTokenProvider provider = new JwtTokenProvider(
                new SecurityProperties(TEST_32BYTE_KEY, 60_000L, 120_000L, TEST_32BYTE_KEY)
        );

        String accessToken = provider.createAccessToken(1L, "user@finguard.ai", UserRole.USER);
        String refreshToken = provider.createRefreshToken(1L);

        assertThatThrownBy(() -> provider.parseAccessToken(refreshToken))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_TOKEN);

        assertThatThrownBy(() -> provider.parseRefreshTokenUserId(accessToken))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_TOKEN);
    }

    @Test
    @DisplayName("만료된 토큰 파싱 시 EXPIRED_TOKEN 예외가 발생한다")
    void expiredTokenThrowsExpiredError() {
        JwtTokenProvider expiredProvider = new JwtTokenProvider(
                new SecurityProperties(TEST_32BYTE_KEY, -1_000L, -1_000L, TEST_32BYTE_KEY)
        );

        String expiredAccess = expiredProvider.createAccessToken(1L, "user@finguard.ai", UserRole.USER);

        assertThatThrownBy(() -> expiredProvider.parseAccessToken(expiredAccess))
                .isInstanceOf(BusinessException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.EXPIRED_TOKEN);
    }
}
