package com.finguard.coreapi.domain.alert.dto;

import com.finguard.coreapi.domain.alert.entity.Alert;
import java.util.List;
import org.springframework.data.domain.Page;

/**
 * 알림 페이징 목록 응답 DTO.
 */
public record AlertPageResponse(
        List<AlertResponse> items,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean hasNext
) {
    public static AlertPageResponse from(Page<Alert> alertPage) {
        List<AlertResponse> items = alertPage.getContent().stream()
                .map(AlertResponse::from)
                .toList();
        return new AlertPageResponse(
                items,
                alertPage.getNumber(),
                alertPage.getSize(),
                alertPage.getTotalElements(),
                alertPage.getTotalPages(),
                alertPage.hasNext()
        );
    }
}
