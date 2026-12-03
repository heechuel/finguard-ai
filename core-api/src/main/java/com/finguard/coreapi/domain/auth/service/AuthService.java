package com.finguard.coreapi.domain.auth.service;

import com.finguard.coreapi.domain.auth.dto.LoginRequest;
import com.finguard.coreapi.domain.auth.dto.RefreshTokenRequest;
import com.finguard.coreapi.domain.auth.dto.SignupRequest;
import com.finguard.coreapi.domain.auth.dto.SignupResponse;
import com.finguard.coreapi.domain.auth.dto.TokenResponse;
import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.domain.user.entity.UserStatus;
import com.finguard.coreapi.domain.user.repository.UserRepository;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import com.finguard.coreapi.global.security.JwtTokenProvider;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 회원가입·로그인·토큰 회전(Rotation)·로그아웃을 처리하는 인증 서비스.
 * BCrypt CPU 연산 및 Redis I/O 구간 동안 HikariCP DB 커넥션을 점유하지 않도록
 * 메서드 전체에 {@code @Transactional}을 걸지 않고 Repository 경계에서만 짧게 사용한다.
 */
@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final RefreshTokenStore refreshTokenStore;

    public SignupResponse signup(SignupRequest request) {
        String normalizedEmail = normalizeEmail(request.email());
        if (userRepository.existsByEmail(normalizedEmail)) {
            throw new BusinessException(ErrorCode.DUPLICATE_EMAIL);
        }

        String passwordHash = passwordEncoder.encode(request.password());
        User user = User.create(normalizedEmail, passwordHash, request.name().trim());
        try {
            User saved = userRepository.save(user);
            return SignupResponse.from(saved);
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException(ErrorCode.DUPLICATE_EMAIL, ex);
        }
    }

    public TokenResponse login(LoginRequest request) {
        String normalizedEmail = normalizeEmail(request.email());
        User user = userRepository.findByEmail(normalizedEmail)
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_CREDENTIALS));

        validateActiveUser(user);

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }

        return issueAndStoreTokens(user);
    }

    public TokenResponse refresh(RefreshTokenRequest request) {
        Long userId;
        try {
            userId = jwtTokenProvider.parseRefreshTokenUserId(request.refreshToken());
        } catch (BusinessException ex) {
            throw new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN, ex);
        }

        if (!refreshTokenStore.matches(userId, request.refreshToken())) {
            throw new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN);
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        validateActiveUser(user);

        // Refresh Token Rotation: 새 토큰 쌍 발급 및 Redis 지문 덮어쓰기로 기존 토큰 즉시 무효화
        return issueAndStoreTokens(user);
    }

    public void logout(Long userId) {
        refreshTokenStore.delete(userId);
    }

    private TokenResponse issueAndStoreTokens(User user) {
        String accessToken = jwtTokenProvider.createAccessToken(user.getId(), user.getEmail(), user.getRole());
        String refreshToken = jwtTokenProvider.createRefreshToken(user.getId());
        refreshTokenStore.save(user.getId(), refreshToken, jwtTokenProvider.getRefreshTokenTtlMs());
        return TokenResponse.of(accessToken, refreshToken, jwtTokenProvider.getAccessTokenTtlSeconds());
    }

    private static void validateActiveUser(User user) {
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.USER_INACTIVE);
        }
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}
