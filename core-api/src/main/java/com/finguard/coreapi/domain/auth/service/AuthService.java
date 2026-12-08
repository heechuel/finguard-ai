package com.finguard.coreapi.domain.auth.service;

import com.finguard.coreapi.domain.auth.dto.LoginRequest;
import com.finguard.coreapi.domain.auth.dto.RefreshTokenRequest;
import com.finguard.coreapi.domain.auth.dto.SignupRequest;
import com.finguard.coreapi.domain.auth.dto.SignupResponse;
import com.finguard.coreapi.domain.auth.dto.TokenResponse;
import com.finguard.coreapi.domain.auth.service.RefreshTokenStore.RotationResult;
import com.finguard.coreapi.domain.transaction.service.MonthlySummaryCacheService;
import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.domain.user.entity.UserStatus;
import com.finguard.coreapi.domain.user.repository.UserRepository;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import com.finguard.coreapi.global.security.AccessTokenRevocationStore;
import com.finguard.coreapi.global.security.JwtTokenProvider;
import com.finguard.coreapi.global.security.JwtTokenProvider.AccessTokenClaims;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 회원가입·로그인·토큰 회전(Rotation)·로그아웃을 처리하는 인증 서비스.
 *
 * <p>보안 및 성능 설계:
 * <ul>
 *   <li>BCrypt CPU 연산 및 Redis I/O 구간 동안 HikariCP DB 커넥션을 점유하지 않도록 메서드 단위 {@code @Transactional}을 피한다.</li>
 *   <li>로그인 시 미등록 계정에도 더미 BCrypt 연산을 수행하고 비밀번호 검증 이후에만 계정 활성 상태를 검사해 사전 인증 상태 오라클과 타이밍 차이를 차단한다.</li>
 *   <li>토큰 회전 시 Redis Lua CAS({@link RefreshTokenStore#rotateIfMatches})로 동시 재발급 이중 발급 및 로그아웃 세션 부활을 원자적으로 차단한다.</li>
 * </ul>
 */
@Service
public class AuthService {

    private static final int BCRYPT_MAX_UTF8_BYTES = 72;
    private static final String DUMMY_TIMING_PASSWORD = "finguard-dummy-timing-guard-password";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final RefreshTokenStore refreshTokenStore;
    private final AccessTokenRevocationStore accessTokenRevocationStore;
    private final MonthlySummaryCacheService monthlySummaryCacheService;
    private final String dummyPasswordHash;

    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            JwtTokenProvider jwtTokenProvider,
            RefreshTokenStore refreshTokenStore,
            AccessTokenRevocationStore accessTokenRevocationStore,
            MonthlySummaryCacheService monthlySummaryCacheService
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtTokenProvider = jwtTokenProvider;
        this.refreshTokenStore = refreshTokenStore;
        this.accessTokenRevocationStore = accessTokenRevocationStore;
        this.monthlySummaryCacheService = monthlySummaryCacheService;
        this.dummyPasswordHash = passwordEncoder.encode(DUMMY_TIMING_PASSWORD);
    }

    public SignupResponse signup(SignupRequest request) {
        if (!isWithinBcryptUtf8Limit(request.password())) {
            throw new BusinessException(
                    ErrorCode.INVALID_INPUT_VALUE,
                    "비밀번호는 UTF-8 기준 72바이트 이하이어야 합니다."
            );
        }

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
        // 서비스 계층 직접 호출에서도 BCrypt 72바이트 절삭 인증 충돌을 이중 방어한다.
        if (!isWithinBcryptUtf8Limit(request.password())) {
            passwordEncoder.matches(DUMMY_TIMING_PASSWORD, dummyPasswordHash);
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }

        String normalizedEmail = normalizeEmail(request.email());
        Optional<User> userOpt = userRepository.findByEmail(normalizedEmail);

        // 미등록 이메일·비활성 계정에도 동일하게 BCrypt 비교를 먼저 수행해 사전 인증 상태 오라클 및 타이밍 차이를 차단한다.
        String targetHash = userOpt.map(User::getPasswordHash).orElse(dummyPasswordHash);
        boolean passwordMatches = passwordEncoder.matches(request.password(), targetHash);
        if (userOpt.isEmpty() || !passwordMatches) {
            throw new BusinessException(ErrorCode.INVALID_CREDENTIALS);
        }

        User user = userOpt.get();
        validateActiveUser(user);

        return issueAndStoreTokens(user);
    }

    public TokenResponse refresh(RefreshTokenRequest request) {
        Long userId;
        try {
            userId = jwtTokenProvider.parseRefreshTokenUserId(request.refreshToken());
        } catch (BusinessException ex) {
            throw new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN, ex);
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        validateActiveUser(user);

        long issuedAtMs = accessTokenRevocationStore.nextValidIssuedAtMs(user.getId());
        String newAccessToken = jwtTokenProvider.createAccessToken(
                user.getId(),
                user.getEmail(),
                user.getRole(),
                issuedAtMs
        );
        String newRefreshToken = jwtTokenProvider.createRefreshToken(user.getId());

        // 단일 Redis Lua CAS로 기존 지문 일치·존재 여부를 원자적으로 검증하고 교체한다.
        // 동시 /refresh 경합 시 정확히 1건만 성공하며, 선행 /logout으로 삭제된 세션은 절대 부활하지 않는다.
        RotationResult result = refreshTokenStore.rotateIfMatches(
                user.getId(),
                request.refreshToken(),
                newRefreshToken,
                jwtTokenProvider.getRefreshTokenTtlMs()
        );
        if (result != RotationResult.ROTATED) {
            throw new BusinessException(ErrorCode.INVALID_REFRESH_TOKEN);
        }

        return TokenResponse.of(newAccessToken, newRefreshToken, jwtTokenProvider.getAccessTokenTtlSeconds());
    }

    public void logout(Long userId) {
        logout(userId, null);
    }

    public void logout(Long userId, AccessTokenClaims accessTokenClaims) {
        refreshTokenStore.delete(userId);
        long nowMs = System.currentTimeMillis();
        if (accessTokenClaims != null) {
            accessTokenRevocationStore.revokeToken(accessTokenClaims.jti(), accessTokenClaims.expiresAt());
            nowMs = Math.max(nowMs, accessTokenClaims.issuedAtMs());
        }
        accessTokenRevocationStore.revokeAllForUser(userId, nowMs, jwtTokenProvider.getAccessTokenTtlMs());
        monthlySummaryCacheService.evictUserSummaries(userId);
    }

    /**
     * 계정 비활성화·탈퇴 시 모든 활성 세션(Access/Refresh)과 월별 지출 집계 캐시를 즉시 일괄 무효화한다.
     */
    public void revokeAllSessionsAndCaches(Long userId) {
        refreshTokenStore.delete(userId);
        accessTokenRevocationStore.revokeAllForUser(
                userId,
                System.currentTimeMillis(),
                jwtTokenProvider.getAccessTokenTtlMs()
        );
        monthlySummaryCacheService.evictUserSummaries(userId);
    }

    private TokenResponse issueAndStoreTokens(User user) {
        long issuedAtMs = accessTokenRevocationStore.nextValidIssuedAtMs(user.getId());
        String accessToken = jwtTokenProvider.createAccessToken(
                user.getId(),
                user.getEmail(),
                user.getRole(),
                issuedAtMs
        );
        String refreshToken = jwtTokenProvider.createRefreshToken(user.getId());
        refreshTokenStore.save(user.getId(), refreshToken, jwtTokenProvider.getRefreshTokenTtlMs());
        return TokenResponse.of(accessToken, refreshToken, jwtTokenProvider.getAccessTokenTtlSeconds());
    }

    private static boolean isWithinBcryptUtf8Limit(String password) {
        return password != null && password.getBytes(StandardCharsets.UTF_8).length <= BCRYPT_MAX_UTF8_BYTES;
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
