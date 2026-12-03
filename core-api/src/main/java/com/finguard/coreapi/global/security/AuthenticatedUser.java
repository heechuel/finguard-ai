package com.finguard.coreapi.global.security;

import com.finguard.coreapi.domain.user.entity.UserRole;
import java.util.Collection;
import java.util.List;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * JWT 인증을 통과한 사용자의 최소 식별 정보를 담는 SecurityContext Principal.
 */
public record AuthenticatedUser(
        Long userId,
        String email,
        UserRole role
) {
    public Collection<? extends GrantedAuthority> authorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
    }
}
