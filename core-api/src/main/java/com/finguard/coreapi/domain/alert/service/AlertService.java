package com.finguard.coreapi.domain.alert.service;

import com.finguard.coreapi.domain.alert.dto.AlertPageResponse;
import com.finguard.coreapi.domain.alert.dto.AlertResponse;
import com.finguard.coreapi.domain.alert.entity.Alert;
import com.finguard.coreapi.domain.alert.entity.AlertStatus;
import com.finguard.coreapi.domain.alert.repository.AlertRepository;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사용자 알림 이력 조회 및 읽음/무시 상태 관리 서비스.
 */
@Service
@RequiredArgsConstructor
public class AlertService {

    private static final int MAX_PAGE_SIZE = 100;

    private final AlertRepository alertRepository;

    @Transactional(readOnly = true)
    public AlertPageResponse getMyAlerts(Long userId, AlertStatus status, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE, "유효하지 않은 페이징 파라미터입니다.");
        }
        PageRequest pageable = PageRequest.of(page, size);
        Page<Alert> alertPage = (status == null)
                ? alertRepository.findAllByUserIdOrderByCreatedAtDesc(userId, pageable)
                : alertRepository.findAllByUserIdAndStatusOrderByCreatedAtDesc(userId, status, pageable);
        return AlertPageResponse.from(alertPage);
    }

    @Transactional
    public AlertResponse markAsRead(Long userId, Long alertId) {
        Alert alert = alertRepository.findByIdAndUserId(alertId, userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.ALERT_NOT_FOUND));
        alert.markAsRead(Instant.now());
        return AlertResponse.from(alert);
    }

    @Transactional
    public AlertResponse dismiss(Long userId, Long alertId) {
        Alert alert = alertRepository.findByIdAndUserId(alertId, userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.ALERT_NOT_FOUND));
        alert.dismiss();
        return AlertResponse.from(alert);
    }
}
