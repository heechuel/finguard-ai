package com.finguard.coreapi.domain.transaction.repository;

import com.finguard.coreapi.domain.transaction.entity.Transaction;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import java.time.Instant;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 카드 거래내역 단건/목록 조회용 JPA 리포지토리.
 * 대량 배치 적재는 {@link TransactionBatchRepository}를 사용한다.
 */
public interface TransactionRepository extends JpaRepository<Transaction, Long>, TransactionQueryRepository {

    long countByCardConnectionId(Long cardConnectionId);

    List<Transaction> findAllByCardConnectionIdOrderByTransactedAtDesc(Long cardConnectionId);

    List<Transaction> findAllByUserIdAndStatusAndTransactedAtGreaterThanEqualAndTransactedAtLessThanOrderByTransactedAtAsc(
            Long userId,
            TransactionStatus status,
            Instant from,
            Instant toExclusive
    );

    Slice<Transaction> findByUserIdAndStatusAndTransactedAtGreaterThanEqualAndTransactedAtLessThanOrderByTransactedAtAscIdAsc(
            Long userId,
            TransactionStatus status,
            Instant from,
            Instant toExclusive,
            Pageable pageable
    );
}
