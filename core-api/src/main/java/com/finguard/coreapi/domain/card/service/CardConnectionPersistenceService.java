package com.finguard.coreapi.domain.card.service;

import com.finguard.coreapi.domain.card.dto.CardConnectionResponse;
import com.finguard.coreapi.domain.card.dto.CardSyncResponse;
import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.domain.card.entity.CardConnection;
import com.finguard.coreapi.domain.card.entity.CardConnectionStatus;
import com.finguard.coreapi.domain.card.external.ExternalTransaction;
import com.finguard.coreapi.domain.card.repository.CardConnectionRepository;
import com.finguard.coreapi.domain.transaction.repository.TransactionBatchRepository;
import com.finguard.coreapi.domain.transaction.repository.TransactionRepository;
import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.domain.user.entity.UserStatus;
import com.finguard.coreapi.domain.user.repository.UserRepository;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 카드 연동 및 거래내역 배치 저장을 짧은 DB 트랜잭션 경계로만 처리하는 영속화 전용 서비스.
 * 외부 카드사 HTTP 호출({@code RestClient})은 호출자 서비스에서 트랜잭션 밖으로 완전히 분리해 DB 커넥션 고갈을 방지한다.
 */
@Service
@RequiredArgsConstructor
public class CardConnectionPersistenceService {

    private final CardConnectionRepository cardConnectionRepository;
    private final UserRepository userRepository;
    private final TransactionRepository transactionRepository;
    private final TransactionBatchRepository transactionBatchRepository;

    @Transactional(readOnly = true)
    public void validateNotAlreadyConnected(Long userId, String tokenFingerprint) {
        Optional<CardConnection> existing =
                cardConnectionRepository.findByUserIdAndTokenFingerprint(userId, tokenFingerprint);
        if (existing.isPresent() && existing.get().getStatus() != CardConnectionStatus.DISCONNECTED) {
            throw new BusinessException(ErrorCode.DUPLICATE_CARD_CONNECTION);
        }
    }

    @Transactional
    public CardConnectionResponse saveOrReconnect(
            Long userId,
            CardCompany cardCompany,
            String cardAlias,
            String maskedCardNumber,
            String encryptedCardToken,
            String tokenFingerprint
    ) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.USER_INACTIVE);
        }

        Optional<CardConnection> existing =
                cardConnectionRepository.findByUserIdAndTokenFingerprint(userId, tokenFingerprint);
        if (existing.isPresent()) {
            CardConnection connection = existing.get();
            if (connection.getStatus() != CardConnectionStatus.DISCONNECTED) {
                throw new BusinessException(ErrorCode.DUPLICATE_CARD_CONNECTION);
            }
            connection.reconnect(cardAlias, maskedCardNumber, encryptedCardToken);
            return CardConnectionResponse.from(connection);
        }

        CardConnection connection = CardConnection.connect(
                user,
                cardCompany,
                cardAlias,
                maskedCardNumber,
                encryptedCardToken,
                tokenFingerprint
        );
        try {
            CardConnection saved = cardConnectionRepository.saveAndFlush(connection);
            return CardConnectionResponse.from(saved);
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException(ErrorCode.DUPLICATE_CARD_CONNECTION, ex);
        }
    }

    @Transactional(readOnly = true)
    public List<CardConnectionResponse> findUserConnections(Long userId) {
        return cardConnectionRepository.findAllByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(CardConnectionResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public SyncTargetSnapshot loadSyncTarget(Long userId, Long connectionId) {
        CardConnection connection = cardConnectionRepository.findByIdAndUserId(connectionId, userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.CARD_CONNECTION_NOT_FOUND));

        if (connection.getStatus() == CardConnectionStatus.DISCONNECTED) {
            throw new BusinessException(ErrorCode.CARD_CONNECTION_DISCONNECTED);
        }

        return new SyncTargetSnapshot(
                connection.getId(),
                connection.getCardCompany(),
                connection.getEncryptedCardToken(),
                connection.getLastSyncedAt()
        );
    }

    @Transactional
    public CardConnectionResponse disconnect(Long userId, Long connectionId) {
        CardConnection connection = cardConnectionRepository.findByIdAndUserId(connectionId, userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.CARD_CONNECTION_NOT_FOUND));
        connection.disconnect();
        return CardConnectionResponse.from(connection);
    }

    @Transactional
    public void markSyncFailed(Long userId, Long connectionId) {
        cardConnectionRepository.findByIdAndUserId(connectionId, userId)
                .filter(conn -> conn.getStatus() != CardConnectionStatus.DISCONNECTED)
                .ifPresent(CardConnection::markSyncFailed);
    }

    @Transactional
    public CardSyncResponse saveTransactionsAndMarkSynced(
            Long userId,
            Long connectionId,
            List<ExternalTransaction> fetchedTransactions,
            Instant syncedFrom,
            Instant syncedTo
    ) {
        CardConnection connection = cardConnectionRepository.findByIdAndUserId(connectionId, userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.CARD_CONNECTION_NOT_FOUND));

        if (connection.getStatus() == CardConnectionStatus.DISCONNECTED) {
            throw new BusinessException(ErrorCode.CARD_CONNECTION_DISCONNECTED);
        }

        long beforeCount = transactionRepository.countByCardConnectionId(connectionId);
        transactionBatchRepository.batchUpsert(userId, connectionId, fetchedTransactions, syncedTo);
        long afterCount = transactionRepository.countByCardConnectionId(connectionId);

        connection.markSynced(syncedTo);

        int fetchedCount = fetchedTransactions.size();
        int insertedCount = (int) Math.max(0L, afterCount - beforeCount);
        int skippedOrUpdatedCount = Math.max(0, fetchedCount - insertedCount);

        return new CardSyncResponse(
                connection.getId(),
                connection.getCardCompany(),
                connection.getStatus(),
                syncedFrom,
                syncedTo,
                fetchedCount,
                insertedCount,
                skippedOrUpdatedCount,
                connection.getLastSyncedAt()
        );
    }

    public record SyncTargetSnapshot(
            Long connectionId,
            CardCompany cardCompany,
            String encryptedCardToken,
            Instant lastSyncedAt
    ) {
    }
}
