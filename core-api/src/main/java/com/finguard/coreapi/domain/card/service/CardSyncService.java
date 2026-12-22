package com.finguard.coreapi.domain.card.service;

import com.finguard.coreapi.domain.alert.service.AlertDetectionService;
import com.finguard.coreapi.domain.card.dto.CardSyncResponse;
import com.finguard.coreapi.domain.card.external.CardCompanyAdapter;
import com.finguard.coreapi.domain.card.external.CardCompanyAdapterRegistry;
import com.finguard.coreapi.domain.card.external.ExternalCardProperties;
import com.finguard.coreapi.domain.card.external.ExternalTransaction;
import com.finguard.coreapi.domain.card.service.CardConnectionPersistenceService.SyncTargetSnapshot;
import com.finguard.coreapi.domain.transaction.service.MonthlySummaryCacheService;
import com.finguard.coreapi.global.crypto.AesCryptoService;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import com.finguard.coreapi.global.lock.RedisDistributedLock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 카드 거래내역 증분 동기화 오케스트레이션 서비스.
 *
 * <p>트랜잭션 경계 설계:
 * <ol>
 *   <li>카드 단위 Redis 분산 락({@code SET NX PX}) 획득으로 동일 카드 동시 동기화 증폭 차단</li>
 *   <li>짧은 읽기 트랜잭션으로 연동 정보 조회 및 소유권/상태 검증</li>
 *   <li>트랜잭션 밖에서 토큰 복호화 및 외부 카드사 API 페이징 수집 ({@code RestClient})</li>
 *   <li>짧은 쓰기 트랜잭션({@code FOR UPDATE})으로 {@code JdbcTemplate} 배치 업서트 및 {@code last_synced_at} 원자적 갱신</li>
 *   <li>동기화 완료 후 월별 지출 집계 Redis 캐시 무효화 및 이상거래·예산 평가 후속 실행</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CardSyncService {

    private static final String SYNC_LOCK_PREFIX = "finguard:lock:card-sync:";
    private static final long SYNC_LOCK_EXTRA_BUFFER_MS = 5_000L;

    private final CardConnectionPersistenceService persistenceService;
    private final CardCompanyAdapterRegistry adapterRegistry;
    private final AesCryptoService aesCryptoService;
    private final ExternalCardProperties properties;
    private final AlertDetectionService alertDetectionService;
    private final MonthlySummaryCacheService monthlySummaryCacheService;
    private final RedisDistributedLock distributedLock;

    public CardSyncResponse syncCardTransactions(Long userId, Long connectionId) {
        // 1. 짧은 읽기 트랜잭션: 소유권·상태 확인 및 암호화 토큰/마지막 동기화 시각 스냅샷 로드
        SyncTargetSnapshot target = persistenceService.loadSyncTarget(userId, connectionId);

        // 2. 카드 단위 배타 분산 락 획득 (동일 카드에 대한 동시 다중 동기화 증폭 차단)
        String lockKey = SYNC_LOCK_PREFIX + connectionId;
        Duration lockTtl = Duration.ofMillis(properties.syncDeadlineMs() + SYNC_LOCK_EXTRA_BUFFER_MS);
        String lockToken = distributedLock.tryLock(lockKey, lockTtl)
                .orElseThrow(() -> new BusinessException(ErrorCode.CARD_SYNC_IN_PROGRESS));

        try {
            // 3. 증분 구간 계산 (재동기화 시 안전 겹침 버퍼 적용, 멱등 키로 중복 방지)
            Instant syncTo = Instant.now().truncatedTo(ChronoUnit.MICROS);
            Instant syncFrom = (target.lastSyncedAt() != null)
                    ? target.lastSyncedAt().minusSeconds(properties.syncOverlapSeconds()).truncatedTo(ChronoUnit.MICROS)
                    : null;

            // 4. 트랜잭션 밖에서 토큰 복호화 후 외부 카드사 거래내역 수집
            String plainToken = aesCryptoService.decrypt(target.encryptedCardToken());
            CardCompanyAdapter adapter = adapterRegistry.getAdapter(target.cardCompany());

            List<ExternalTransaction> fetchedTransactions;
            try {
                fetchedTransactions = adapter.fetchTransactions(userId, plainToken, syncFrom, syncTo);
            } catch (BusinessException ex) {
                if (shouldMarkSyncFailed(ex.getErrorCode())) {
                    persistenceService.markSyncFailed(userId, connectionId);
                }
                log.warn("카드 거래내역 동기화 실패: userId={}, connectionId={}, cardCompany={}, errorCode={}",
                        userId, connectionId, target.cardCompany(), ex.getErrorCode().getCode());
                throw ex;
            } catch (RuntimeException ex) {
                persistenceService.markSyncFailed(userId, connectionId);
                log.warn("카드 거래내역 동기화 실패: userId={}, connectionId={}, cardCompany={}",
                        userId, connectionId, target.cardCompany());
                throw ex;
            }

            // 5. 짧은 쓰기 트랜잭션: JdbcTemplate 배치 업서트 + last_synced_at 갱신
            CardSyncResponse response = persistenceService.saveTransactionsAndMarkSynced(
                    userId,
                    connectionId,
                    fetchedTransactions,
                    syncFrom,
                    syncTo
            );
            log.info("카드 거래내역 증분 동기화 완료: userId={}, connectionId={}, cardCompany={}, fetched={}, inserted={}",
                    userId, connectionId, target.cardCompany(), response.fetchedCount(), response.insertedCount());

            // 6. 신규/변경 거래가 수집된 경우 월별 집계 캐시 무효화 및 이상거래/예산 분석 자동 트리거
            if (response.fetchedCount() > 0) {
                monthlySummaryCacheService.evictUserSummaries(userId);
                try {
                    alertDetectionService.analyzeAfterSync(userId, syncFrom, syncTo);
                } catch (RuntimeException ex) {
                    log.warn("동기화 후 이상거래/예산 분석 실패(거래 적재는 정상 유지): userId={}, connectionId={}",
                            userId, connectionId, ex);
                }
            }
            return response;
        } finally {
            distributedLock.unlock(lockKey, lockToken);
        }
    }

    /**
     * 로컬 회복탄력성 거부(Circuit OPEN, Bulkhead 초과, 사용자 동시 요청 초과 등)는 정상 사용자의 카드 상태를
     * SYNC_FAILED로 오염시키지 않는다.
     */
    private static boolean shouldMarkSyncFailed(ErrorCode errorCode) {
        return switch (errorCode) {
            case EXTERNAL_CARD_CIRCUIT_OPEN,
                    EXTERNAL_CARD_BULKHEAD_FULL,
                    EXTERNAL_CARD_USER_CONCURRENCY_LIMIT,
                    CARD_SYNC_IN_PROGRESS,
                    CARD_CONNECTION_DISCONNECTED -> false;
            default -> true;
        };
    }
}
