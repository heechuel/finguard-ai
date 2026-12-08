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
 *   <li>짧은 읽기 트랜잭션으로 연동 정보 조회 및 소유권/상태 검증</li>
 *   <li>트랜잭션 밖에서 토큰 복호화 및 외부 카드사 API 페이징 전량 수집 ({@code RestClient})</li>
 *   <li>짧은 쓰기 트랜잭션으로 {@code JdbcTemplate} 배치 업서트 및 {@code last_synced_at} 원자적 갱신</li>
 *   <li>동기화 완료 후 월별 지출 집계 Redis 캐시 무효화 및 이상거래·예산 평가 후속 실행</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CardSyncService {

    private final CardConnectionPersistenceService persistenceService;
    private final CardCompanyAdapterRegistry adapterRegistry;
    private final AesCryptoService aesCryptoService;
    private final ExternalCardProperties properties;
    private final AlertDetectionService alertDetectionService;
    private final MonthlySummaryCacheService monthlySummaryCacheService;

    public CardSyncResponse syncCardTransactions(Long userId, Long connectionId) {
        // 1. 짧은 읽기 트랜잭션: 소유권·상태 확인 및 암호화 토큰/마지막 동기화 시각 스냅샷 로드
        SyncTargetSnapshot target = persistenceService.loadSyncTarget(userId, connectionId);

        // 2. 증분 구간 계산 (재동기화 시 안전 겹침 버퍼 적용, 멱등 키로 중복 방지)
        Instant syncTo = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant syncFrom = (target.lastSyncedAt() != null)
                ? target.lastSyncedAt().minusSeconds(properties.syncOverlapSeconds()).truncatedTo(ChronoUnit.MICROS)
                : null;

        // 3. 트랜잭션 밖에서 토큰 복호화 후 외부 카드사 거래내역 수집
        String plainToken = aesCryptoService.decrypt(target.encryptedCardToken());
        CardCompanyAdapter adapter = adapterRegistry.getAdapter(target.cardCompany());

        List<ExternalTransaction> fetchedTransactions;
        try {
            fetchedTransactions = adapter.fetchTransactions(plainToken, syncFrom, syncTo);
        } catch (RuntimeException ex) {
            persistenceService.markSyncFailed(userId, connectionId);
            log.warn("카드 거래내역 동기화 실패: userId={}, connectionId={}, cardCompany={}",
                    userId, connectionId, target.cardCompany());
            throw ex;
        }

        // 4. 짧은 쓰기 트랜잭션: JdbcTemplate 배치 업서트 + last_synced_at 갱신
        CardSyncResponse response = persistenceService.saveTransactionsAndMarkSynced(
                userId,
                connectionId,
                fetchedTransactions,
                syncFrom,
                syncTo
        );
        log.info("카드 거래내역 증분 동기화 완료: userId={}, connectionId={}, cardCompany={}, fetched={}, inserted={}",
                userId, connectionId, target.cardCompany(), response.fetchedCount(), response.insertedCount());

        // 5. 신규/변경 거래가 수집된 경우 월별 집계 캐시 무효화 및 이상거래/예산 분석 자동 트리거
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
    }
}
