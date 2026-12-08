package com.finguard.coreapi.global.security;

import com.finguard.coreapi.domain.user.entity.UserRole;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Component;

/**
 * JJWT 0.12.x 기반 Access/Refresh JWT 발급 및 서명·만료·토큰 유형 검증기.
 */
@Component
public class JwtTokenProvider {

    public static final String TOKEN_TYPE_ACCESS = "ACCESS";
    public static final String TOKEN_TYPE_REFRESH = "REFRESH";
    private static final String CLAIM_EMAIL = "email";
    private static final String CLAIM_ROLE = "role";
    private static final String CLAIM_TYPE = "type";
    private static final String CLAIM_ISSUED_AT_MS = "iat_ms";
    private static final int MIN_HMAC_KEY_BYTES = 32;

    private final SecretKey secretKey;
    private final long accessTokenTtlMs;
    private final long refreshTokenTtlMs;

    public JwtTokenProvider(SecurityProperties securityProperties) {
        byte[] keyBytes = decodeAndValidateKey(securityProperties.jwtSecretKey());
        this.secretKey = Keys.hmacShaKeyFor(keyBytes);
        this.accessTokenTtlMs = securityProperties.accessTokenTtlMs();
        this.refreshTokenTtlMs = securityProperties.refreshTokenTtlMs();
    }

    public String createAccessToken(Long userId, String email, UserRole role) {
        return createAccessToken(userId, email, role, System.currentTimeMillis());
    }

    public String createAccessToken(Long userId, String email, UserRole role, long issuedAtMs) {
        Instant issuedAt = Instant.ofEpochMilli(issuedAtMs);
        Instant expiry = issuedAt.plusMillis(accessTokenTtlMs);
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(String.valueOf(userId))
                .claim(CLAIM_EMAIL, email)
                .claim(CLAIM_ROLE, role.name())
                .claim(CLAIM_TYPE, TOKEN_TYPE_ACCESS)
                .claim(CLAIM_ISSUED_AT_MS, issuedAtMs)
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(expiry))
                .signWith(secretKey)
                .compact();
    }

    public String createRefreshToken(Long userId) {
        Instant now = Instant.now();
        Instant expiry = now.plusMillis(refreshTokenTtlMs);
        return Jwts.builder()
                .id(UUID.randomUUID().toString())
                .subject(String.valueOf(userId))
                .claim(CLAIM_TYPE, TOKEN_TYPE_REFRESH)
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .signWith(secretKey)
                .compact();
    }

    public AuthenticatedUser parseAccessToken(String token) {
        return parseAccessTokenDetails(token).user();
    }

    public AccessTokenClaims parseAccessTokenDetails(String token) {
        Claims claims = parseClaims(token);
        validateTokenType(claims, TOKEN_TYPE_ACCESS);
        try {
            Long userId = Long.parseLong(claims.getSubject());
            String email = claims.get(CLAIM_EMAIL, String.class);
            String roleName = claims.get(CLAIM_ROLE, String.class);
            String jti = claims.getId();
            Date expiration = claims.getExpiration();
            if (email == null || roleName == null || jti == null || jti.isBlank() || expiration == null) {
                throw new BusinessException(ErrorCode.INVALID_TOKEN);
            }
            Long issuedAtMsClaim = claims.get(CLAIM_ISSUED_AT_MS, Long.class);
            long issuedAtMs;
            if (issuedAtMsClaim != null) {
                issuedAtMs = issuedAtMsClaim;
            } else if (claims.getIssuedAt() != null) {
                issuedAtMs = claims.getIssuedAt().getTime();
            } else {
                throw new BusinessException(ErrorCode.INVALID_TOKEN);
            }
            AuthenticatedUser user = new AuthenticatedUser(userId, email, UserRole.valueOf(roleName));
            return new AccessTokenClaims(user, jti, issuedAtMs, expiration.toInstant());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.INVALID_TOKEN, ex);
        }
    }

    public Long parseRefreshTokenUserId(String token) {
        Claims claims = parseClaims(token);
        validateTokenType(claims, TOKEN_TYPE_REFRESH);
        try {
            return Long.parseLong(claims.getSubject());
        } catch (NumberFormatException ex) {
            throw new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN, ex);
        }
    }

    public long getAccessTokenTtlSeconds() {
        return accessTokenTtlMs / 1000L;
    }

    public long getAccessTokenTtlMs() {
        return accessTokenTtlMs;
    }

    public long getRefreshTokenTtlMs() {
        return refreshTokenTtlMs;
    }

    /**
     * Access JWT 파싱 결과(사용자 식별 정보 + 폐기 검증용 jti/발급시각/만료시각).
     */
    public record AccessTokenClaims(
            AuthenticatedUser user,
            String jti,
            long issuedAtMs,
            Instant expiresAt
    ) {
    }

    private Claims parseClaims(String token) {
        try {
            return Jwts.parser()
                    .verifyWith(secretKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
        } catch (ExpiredJwtException ex) {
            throw new BusinessException(ErrorCode.EXPIRED_TOKEN, ex);
        } catch (JwtException | IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.INVALID_TOKEN, ex);
        }
    }

    private void validateTokenType(Claims claims, String expectedType) {
        String actualType = claims.get(CLAIM_TYPE, String.class);
        if (!expectedType.equals(actualType)) {
            throw new BusinessException(ErrorCode.INVALID_TOKEN);
        }
    }

    private static byte[] decodeAndValidateKey(String base64Key) {
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(base64Key);
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("JWT 시크릿 키는 올바른 Base64 형식이어야 합니다.", ex);
        }
        if (keyBytes.length < MIN_HMAC_KEY_BYTES) {
            throw new IllegalStateException(
                    "JWT 시크릿 키는 최소 32바이트(256비트) 이상이어야 합니다. 현재 길이: " + keyBytes.length
            );
        }
        return keyBytes;
    }
}
