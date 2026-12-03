package com.finguard.coreapi.domain.card.repository;

import com.finguard.coreapi.domain.card.entity.CardConnection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 외부 카드사 연동 정보 JPA 리포지토리.
 */
public interface CardConnectionRepository extends JpaRepository<CardConnection, Long> {

    Optional<CardConnection> findByUserIdAndTokenFingerprint(Long userId, String tokenFingerprint);

    List<CardConnection> findAllByUserIdOrderByCreatedAtDesc(Long userId);

    Optional<CardConnection> findByIdAndUserId(Long id, Long userId);
}
