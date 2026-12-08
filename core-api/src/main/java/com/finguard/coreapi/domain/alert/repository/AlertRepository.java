package com.finguard.coreapi.domain.alert.repository;

import com.finguard.coreapi.domain.alert.entity.Alert;
import com.finguard.coreapi.domain.alert.entity.AlertStatus;
import com.finguard.coreapi.domain.alert.entity.AlertType;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 이상거래 탐지 및 예산 경고 알림 JPA 리포지토리.
 * {@code idx_alerts_user_status_created (user_id, status, created_at)} 인덱스를 활용해 미확인 알림을 조회한다.
 */
public interface AlertRepository extends JpaRepository<Alert, Long> {

    boolean existsByTransactionIdAndAlertType(Long transactionId, AlertType alertType);

    boolean existsByUserIdAndAlertTypeAndTitle(Long userId, AlertType alertType, String title);

    Page<Alert> findAllByUserIdOrderByCreatedAtDesc(Long userId, Pageable pageable);

    Page<Alert> findAllByUserIdAndStatusOrderByCreatedAtDesc(Long userId, AlertStatus status, Pageable pageable);

    Optional<Alert> findByIdAndUserId(Long id, Long userId);
}
