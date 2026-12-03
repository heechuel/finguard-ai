package com.finguard.coreapi.domain.user.dto;

import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.domain.user.entity.UserRole;
import com.finguard.coreapi.domain.user.entity.UserStatus;
import java.time.Instant;

/**
 * 인증된 사용자 본인 프로필 조회 응답 DTO.
 */
public record UserProfileResponse(
        Long userId,
        String email,
        String name,
        UserRole role,
        UserStatus status,
        Instant createdAt
) {
    public static UserProfileResponse from(User user) {
        return new UserProfileResponse(
                user.getId(),
                user.getEmail(),
                user.getName(),
                user.getRole(),
                user.getStatus(),
                user.getCreatedAt()
        );
    }
}
