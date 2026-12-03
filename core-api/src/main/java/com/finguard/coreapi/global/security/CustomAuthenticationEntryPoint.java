package com.finguard.coreapi.global.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.finguard.coreapi.global.common.ApiResponse;
import com.finguard.coreapi.global.error.ErrorCode;
import com.finguard.coreapi.global.error.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.stereotype.Component;

/**
 * 필터 계층에서 인증 실패(401) 발생 시 표준 {@link ApiResponse} JSON을 반환하는 EntryPoint.
 */
@Component
@RequiredArgsConstructor
public class CustomAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final ObjectMapper objectMapper;

    @Override
    public void commence(
            HttpServletRequest request,
            HttpServletResponse response,
            AuthenticationException authException
    ) throws IOException {
        Object attr = request.getAttribute(JwtAuthenticationFilter.AUTH_ERROR_CODE_ATTR);
        ErrorCode errorCode = (attr instanceof ErrorCode code) ? code : ErrorCode.UNAUTHORIZED;

        response.setStatus(errorCode.getStatus().value());
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getWriter(), ApiResponse.fail(ErrorResponse.of(errorCode)));
    }
}
