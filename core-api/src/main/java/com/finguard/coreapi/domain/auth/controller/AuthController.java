package com.finguard.coreapi.domain.auth.controller;

import com.finguard.coreapi.domain.auth.dto.LoginRequest;
import com.finguard.coreapi.domain.auth.dto.RefreshTokenRequest;
import com.finguard.coreapi.domain.auth.dto.SignupRequest;
import com.finguard.coreapi.domain.auth.dto.SignupResponse;
import com.finguard.coreapi.domain.auth.dto.TokenResponse;
import com.finguard.coreapi.domain.auth.service.AuthService;
import com.finguard.coreapi.global.common.ApiResponse;
import com.finguard.coreapi.global.security.AuthenticatedUser;
import com.finguard.coreapi.global.security.JwtAuthenticationFilter;
import com.finguard.coreapi.global.security.JwtTokenProvider.AccessTokenClaims;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 회원 인증(회원가입·로그인·토큰 재발급·로그아웃) REST 컨트롤러.
 */
@Tag(name = "Auth", description = "회원가입·로그인·JWT 토큰 재발급 및 로그아웃 API")
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @Operation(summary = "회원가입", description = "이메일·비밀번호·이름으로 신규 회원을 등록합니다.")
    @PostMapping("/signup")
    public ResponseEntity<ApiResponse<SignupResponse>> signup(@Valid @RequestBody SignupRequest request) {
        SignupResponse response = authService.signup(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(response));
    }

    @Operation(summary = "로그인", description = "이메일·비밀번호 검증 후 Access/Refresh JWT를 발급합니다.")
    @PostMapping("/login")
    public ResponseEntity<ApiResponse<TokenResponse>> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok(ApiResponse.ok(authService.login(request)));
    }

    @Operation(summary = "토큰 재발급 (Rotation)", description = "유효한 Refresh Token으로 새 Access/Refresh 토큰을 발급합니다.")
    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<TokenResponse>> refresh(@Valid @RequestBody RefreshTokenRequest request) {
        return ResponseEntity.ok(ApiResponse.ok(authService.refresh(request)));
    }

    @Operation(summary = "로그아웃", description = "Refresh Token·Access JWT 및 사용자 캐시를 즉시 무효화합니다.")
    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
            @AuthenticationPrincipal AuthenticatedUser user,
            HttpServletRequest request
    ) {
        Object attr = request.getAttribute(JwtAuthenticationFilter.ACCESS_TOKEN_CLAIMS_ATTR);
        AccessTokenClaims accessTokenClaims = (attr instanceof AccessTokenClaims claims) ? claims : null;
        authService.logout(user.userId(), accessTokenClaims);
        return ResponseEntity.ok(ApiResponse.ok());
    }
}
