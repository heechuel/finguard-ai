package com.finguard.coreapi.domain.transaction.repository;

import com.finguard.coreapi.domain.card.external.ExternalTransaction;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 대량 카드 거래내역 배치 적재 전용 {@link JdbcTemplate} 리포지토리.
 * MySQL {@code AUTO_INCREMENT(IDENTITY)} 전략에서는 JPA 배치 INSERT가 비활성화되므로
 * {@code JdbcTemplate.batchUpdate} + {@code rewriteBatchedStatements=true} 조합으로 멀티로우 배치 업서트를 수행한다.
 * {@code uk_transactions_card_external (card_connection_id, external_tx_id)}를 기준으로 멱등성을 보장한다.
 */
@Repository
@RequiredArgsConstructor
public class TransactionBatchRepository {

    private static final int BATCH_CHUNK_SIZE = 500;

    private static final String BATCH_UPSERT_SQL = """
            INSERT INTO transactions (
                user_id,
                card_connection_id,
                external_tx_id,
                merchant_name,
                category,
                amount,
                currency,
                status,
                transacted_at,
                created_at,
                updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON DUPLICATE KEY UPDATE
                merchant_name = VALUES(merchant_name),
                category = VALUES(category),
                amount = VALUES(amount),
                status = VALUES(status),
                updated_at = VALUES(updated_at)
            """;

    private final JdbcTemplate jdbcTemplate;

    public void batchUpsert(
            Long userId,
            Long cardConnectionId,
            List<ExternalTransaction> transactions,
            Instant now
    ) {
        if (transactions == null || transactions.isEmpty()) {
            return;
        }
        List<ExternalTransaction> sanitized = transactions.stream()
                .filter(java.util.Objects::nonNull)
                .toList();
        if (sanitized.isEmpty()) {
            return;
        }
        LocalDateTime utcNow = toUtcLocalDateTime(now);
        for (int start = 0; start < sanitized.size(); start += BATCH_CHUNK_SIZE) {
            int end = Math.min(start + BATCH_CHUNK_SIZE, sanitized.size());
            List<ExternalTransaction> chunk = sanitized.subList(start, end);
            executeChunk(userId, cardConnectionId, chunk, utcNow);
        }
    }

    private void executeChunk(
            Long userId,
            Long cardConnectionId,
            List<ExternalTransaction> chunk,
            LocalDateTime utcNow
    ) {
        jdbcTemplate.batchUpdate(BATCH_UPSERT_SQL, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                ExternalTransaction tx = chunk.get(i);
                ps.setLong(1, userId);
                ps.setLong(2, cardConnectionId);
                ps.setString(3, tx.externalTxId());
                ps.setString(4, tx.merchantName());
                ps.setString(5, tx.category().name());
                ps.setLong(6, tx.amount());
                ps.setString(7, tx.currency());
                ps.setString(8, tx.status().name());
                ps.setObject(9, toUtcLocalDateTime(tx.transactedAt()));
                ps.setObject(10, utcNow);
                ps.setObject(11, utcNow);
            }

            @Override
            public int getBatchSize() {
                return chunk.size();
            }
        });
    }

    private static LocalDateTime toUtcLocalDateTime(Instant instant) {
        return LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
