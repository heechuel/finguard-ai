package com.finguard.coreapi.global.security;

import com.finguard.coreapi.domain.user.entity.UserStatus;
import com.finguard.coreapi.domain.user.repository.UserRepository;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import com.finguard.coreapi.global.security.JwtTokenProvider.AccessTokenClaims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authorization Bearer Access JWT를 검증하여 SecurityContext에 {@link AuthenticatedUser}를 등록하는 필터.
 *
 * <p>보안 설계:
 * <ul>
 *   <li>서명·만료·유형 검증 이후 Redis {@link AccessTokenRevocationStore}에서 로그아웃·일괄 폐기 여부를 확인한다(Fail-Closed).</li>
 *   <li>경량 프로젝션 쿼리로 DB {@link UserStatus#ACTIVE} 여부를 실시간 확인해 비활성·탈퇴 계정의 잔여 토큰 사용을 차단한다.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    public static final String AUTH_ERROR_CODE_ATTR = "FINGUARD_AUTH_ERROR_CODE";
    public static final String ACCESS_TOKEN_CLAIMS_ATTR = "FINGUARD_ACCESS_TOKEN_CLAIMS";
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenProvider jwtTokenProvider;
    private final AccessTokenRevocationStore accessTokenRevocationStore;
    private final UserRepository userRepository;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String token = resolveBearerToken(request);
        if (token != null) {
            try {
                AccessTokenClaims claims = jwtTokenProvider.parseAccessTokenDetails(token);
                AuthenticatedUser authenticatedUser = claims.user();

                if (accessTokenRevocationStore.isRevoked(
                        claims.jti(),
                        authenticatedUser.userId(),
                        claims.issuedAtMs()
                )) {
                    throw new BusinessException(ErrorCode.INVALID_TOKEN);
                }

                UserStatus status = userRepository.findStatusById(authenticatedUser.userId())
                        .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_TOKEN));
                if (status != UserStatus.ACTIVE) {
                    throw new BusinessException(ErrorCode.USER_INACTIVE);
                }

                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(
                                authenticatedUser,
                                null,
                                authenticatedUser.authorities()
                        );
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(authentication);
                request.setAttribute(ACCESS_TOKEN_CLAIMS_ATTR, claims);
            } catch (BusinessException ex) {
                SecurityContextHolder.clearContext();
                request.setAttribute(AUTH_ERROR_CODE_ATTR, ex.getErrorCode());
                log.debug("JWT 인증 실패: code={}", ex.getErrorCode().getCode());
            } catch (RuntimeException ex) {
                // Redis/DB 상태 검증 장애 시 인증 경계는 Fail-Closed로 차단한다.
                SecurityContextHolder.clearContext();
                request.setAttribute(AUTH_ERROR_CODE_ATTR, ErrorCode.INTERNAL_SERVER_ERROR);
                log.error("JWT 폐기/계정 상태 검증 중 인프라 오류(Fail-Closed 차단): reason={}",
                        ex.getClass().getSimpleName());
            }
        }
        filterChain.doFilter(request, response);
    }

    private String resolveBearerToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (StringUtils.hasText(header) && header.startsWith(BEARER_PREFIX)) {
            return header.substring(BEARER_PREFIX.length()).trim();
        }
        return null;
    }
}
