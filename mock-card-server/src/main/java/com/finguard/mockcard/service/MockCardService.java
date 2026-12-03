package com.finguard.mockcard.service;

import com.finguard.mockcard.domain.FaultInjectionPolicy;
import com.finguard.mockcard.domain.MockCardAccount;
import com.finguard.mockcard.domain.MockCardCompany;
import com.finguard.mockcard.domain.MockTransactionRecord;
import com.finguard.mockcard.exception.MockCardException;
import com.finguard.mockcard.store.InMemoryCardStore;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * Mock 카드사 A/B 인증·조회 및 관리자 시드/장애 제어 서비스.
 */
@Service
@RequiredArgsConstructor
public class MockCardService {

    private static final List<String> SAMPLE_CATEGORIES = List.of(
            "FOOD", "TRANSPORT", "SHOPPING", "UTILITY", "HEALTH", "ENTERTAINMENT", "ETC"
    );
    private static final List<String> SAMPLE_MERCHANTS = List.of(
            "스타벅스", "GS25", "카카오택시", "쿠팡", "이마트", "올리브영", "교보문고"
    );

    private final InMemoryCardStore store;
    private final FaultInjector faultInjector;

    public MockCardAccount verifyCard(MockCardCompany company, String cardToken) {
        faultInjector.apply(company);
        return requireActiveAccount(company, cardToken);
    }

    /**
     * 카드사 A용 커서 기반 페이징 조회.
     */
    public CursorPageResult getTransactionsByCursor(
            MockCardCompany company,
            String cardToken,
            Instant from,
            Instant to,
            String cursor,
            int size
    ) {
        faultInjector.apply(company);
        requireActiveAccount(company, cardToken);

        int safeSize = Math.max(1, Math.min(size, 500));
        List<MockTransactionRecord> all = store.findTransactions(company, cardToken, from, to);

        int startIndex = 0;
        if (cursor != null && !cursor.isBlank()) {
            boolean found = false;
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).externalTxId().equals(cursor)) {
                    startIndex = i + 1;
                    found = true;
                    break;
                }
            }
            if (!found) {
                return new CursorPageResult(List.of(), null, false);
            }
        }

        if (startIndex >= all.size()) {
            return new CursorPageResult(List.of(), null, false);
        }

        int endIndex = Math.min(startIndex + safeSize, all.size());
        List<MockTransactionRecord> pageItems = all.subList(startIndex, endIndex);
        boolean hasNext = endIndex < all.size();
        String nextCursor = hasNext ? pageItems.get(pageItems.size() - 1).externalTxId() : null;
        return new CursorPageResult(pageItems, nextCursor, hasNext);
    }

    /**
     * 카드사 B용 오프셋(page/limit) 기반 페이징 조회.
     */
    public OffsetPageResult getTransactionsByPage(
            MockCardCompany company,
            String cardToken,
            Instant since,
            Instant until,
            int page,
            int limit
    ) {
        faultInjector.apply(company);
        requireActiveAccount(company, cardToken);

        int safePage = Math.max(0, page);
        int safeLimit = Math.max(1, Math.min(limit, 500));
        List<MockTransactionRecord> all = store.findTransactions(company, cardToken, since, until);

        int fromIndex = safePage * safeLimit;
        if (fromIndex >= all.size()) {
            return new OffsetPageResult(List.of(), safePage, safeLimit, all.size(), false);
        }

        int toIndex = Math.min(fromIndex + safeLimit, all.size());
        List<MockTransactionRecord> items = all.subList(fromIndex, toIndex);
        boolean hasMore = toIndex < all.size();
        return new OffsetPageResult(items, safePage, safeLimit, all.size(), hasMore);
    }

    public int createMockCardWithSeed(
            MockCardCompany company,
            String cardToken,
            String cardName,
            String maskedCardNumber,
            int seedCount
    ) {
        int safeCount = Math.max(0, Math.min(seedCount, 50_000));
        List<MockTransactionRecord> generated = new ArrayList<>(safeCount);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        String prefix = company == MockCardCompany.CARD_A ? "CA-SEED-" : "CB-SEED-";

        for (int i = 0; i < safeCount; i++) {
            String category = SAMPLE_CATEGORIES.get(i % SAMPLE_CATEGORIES.size());
            String merchant = SAMPLE_MERCHANTS.get(i % SAMPLE_MERCHANTS.size()) + " #" + (i + 1);
            long amount = 3_000L + ((i * 1_750L) % 120_000L);
            String txId = prefix + UUID.randomUUID().toString().substring(0, 8) + "-" + i;
            generated.add(new MockTransactionRecord(
                    txId,
                    merchant,
                    category,
                    amount,
                    "KRW",
                    "APPROVED",
                    now.minus(i * 15L, ChronoUnit.MINUTES)
            ));
        }

        store.registerCard(
                company,
                cardToken,
                new MockCardAccount(company, cardName, maskedCardNumber, true),
                generated
        );
        return generated.size();
    }

    public int appendTransactions(
            MockCardCompany company,
            String cardToken,
            List<MockTransactionRecord> records
    ) {
        requireActiveAccount(company, cardToken);
        return store.appendTransactions(company, cardToken, records);
    }

    public FaultInjectionPolicy updateFaultPolicy(MockCardCompany company, FaultInjectionPolicy policy) {
        store.updateFaultPolicy(company, policy);
        return policy;
    }

    public Map<MockCardCompany, FaultInjectionPolicy> getFaultPolicies() {
        return store.getAllFaultPolicies();
    }

    public void resetFaultPolicies() {
        store.resetFaultPolicies();
    }

    private MockCardAccount requireActiveAccount(MockCardCompany company, String cardToken) {
        if (cardToken == null || cardToken.isBlank()) {
            throw new MockCardException(
                    HttpStatus.UNAUTHORIZED,
                    "MOCK_INVALID_TOKEN",
                    "유효하지 않은 카드 식별 토큰입니다."
            );
        }
        MockCardAccount account = store.findAccount(company, cardToken)
                .orElseThrow(() -> new MockCardException(
                        HttpStatus.UNAUTHORIZED,
                        "MOCK_INVALID_TOKEN",
                        "등록되지 않은 카드 식별 토큰입니다."
                ));
        if (!account.active()) {
            throw new MockCardException(
                    HttpStatus.FORBIDDEN,
                    "MOCK_INACTIVE_CARD",
                    "정지되었거나 비활성화된 카드입니다."
            );
        }
        return account;
    }

    public record CursorPageResult(
            List<MockTransactionRecord> items,
            String nextCursor,
            boolean hasNext
    ) {
    }

    public record OffsetPageResult(
            List<MockTransactionRecord> items,
            int page,
            int limit,
            int totalCount,
            boolean hasMore
    ) {
    }
}
