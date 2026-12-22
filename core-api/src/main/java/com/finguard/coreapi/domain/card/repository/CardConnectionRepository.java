package com.finguard.coreapi.domain.card.repository;

import com.finguard.coreapi.domain.card.entity.CardConnection;
import com.finguard.coreapi.domain.card.entity.CardConnectionStatus;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 외부 카드사 연동 정보 JPA 리포지토리.
 */
public interface CardConnectionRepository extends JpaRepository<CardConnection, Long> {

    Optional<CardConnection> findByUserIdAndTokenFingerprint(Long userId, String tokenFingerprint);

    boolean existsByTokenFingerprintAndUserIdNotAndStatusNot(
            String tokenFingerprint,
            Long userId,
            CardConnectionStatus status
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT cc FROM CardConnection cc WHERE cc.tokenFingerprint = :tokenFingerprint")
    List<CardConnection> findAllByTokenFingerprintForUpdate(@Param("tokenFingerprint") String tokenFingerprint);

    List<CardConnection> findAllByUserIdOrderByCreatedAtDesc(Long userId);

    Optional<CardConnection> findByIdAndUserId(Long id, Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT cc FROM CardConnection cc WHERE cc.id = :id AND cc.user.id = :userId")
    Optional<CardConnection> findByIdAndUserIdForUpdate(@Param("id") Long id, @Param("userId") Long userId);
}
