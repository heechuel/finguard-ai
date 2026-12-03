package com.finguard.coreapi.domain.auth.dto;

import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.domain.user.entity.UserRole;
import java.time.Instant;

/**
 * 회원가입 응답 DTO.
 */
public record SignupResponse(
        Long userId,
        String email,
        String name,
        UserRole role,
        Instant createdAt
) {
    public static SignupResponse from(User user) {
        return new SignupResponse(
                user.getId(),
                user.getEmail(),
                user.getName(),
                user.getRole(),
                user.getCreatedAt()
        );
    }
}
