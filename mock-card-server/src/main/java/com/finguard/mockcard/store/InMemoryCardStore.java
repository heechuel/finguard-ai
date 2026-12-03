package com.finguard.mockcard.store;

import com.finguard.mockcard.domain.FaultInjectionPolicy;
import com.finguard.mockcard.domain.MockCardAccount;
import com.finguard.mockcard.domain.MockCardCompany;
import com.finguard.mockcard.domain.MockTransactionRecord;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Component;

/**
 * JPA/DB 없이 {@link ConcurrentHashMap}만으로 동작하는 스레드 안전(Thread-safe) 인메모리 카드·거래 저장소.
 * 기동 시 카드사 A/B 기본 테스트 시드를 적재한다.
 */
@Component
public class InMemoryCardStore {

    public static final String SEED_CARD_A_TOKEN = "card-a-token-001";
    public static final String SEED_CARD_B_TOKEN = "card-b-token-001";

    private static final Comparator<MockTransactionRecord> LATEST_FIRST =
            Comparator.comparing(MockTransactionRecord::transactedAt).reversed()
                    .thenComparing(MockTransactionRecord::externalTxId, Comparator.reverseOrder());

    private final ConcurrentHashMap<String, MockCardAccount> accounts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<MockTransactionRecord>> transactions =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<MockCardCompany, FaultInjectionPolicy> faultPolicies =
            new ConcurrentHashMap<>();

    public InMemoryCardStore() {
        initializeDefaults();
    }

    public void initializeDefaults() {
        faultPolicies.put(MockCardCompany.CARD_A, FaultInjectionPolicy.normal());
        faultPolicies.put(MockCardCompany.CARD_B, FaultInjectionPolicy.normal());

        registerCard(
                MockCardCompany.CARD_A,
                SEED_CARD_A_TOKEN,
                new MockCardAccount(MockCardCompany.CARD_A, "A카드 플러스", "1234-****-****-5678", true),
                buildSeedCardATransactions()
        );

        registerCard(
                MockCardCompany.CARD_B,
                SEED_CARD_B_TOKEN,
                new MockCardAccount(MockCardCompany.CARD_B, "B카드 스마트", "5678-****-****-9012", true),
                buildSeedCardBTransactions()
        );
    }

    public void registerCard(
            MockCardCompany company,
            String cardToken,
            MockCardAccount account,
            List<MockTransactionRecord> initialTransactions
    ) {
        String key = storeKey(company, cardToken);
        accounts.put(key, account);
        transactions.put(key, new CopyOnWriteArrayList<>(initialTransactions));
    }

    public Optional<MockCardAccount> findAccount(MockCardCompany company, String cardToken) {
        return Optional.ofNullable(accounts.get(storeKey(company, cardToken)));
    }

    public List<MockTransactionRecord> findTransactions(
            MockCardCompany company,
            String cardToken,
            Instant from,
            Instant to
    ) {
        List<MockTransactionRecord> list = transactions.getOrDefault(
                storeKey(company, cardToken),
                new CopyOnWriteArrayList<>()
        );
        return list.stream()
                .filter(tx -> from == null || !tx.transactedAt().isBefore(from))
                .filter(tx -> to == null || !tx.transactedAt().isAfter(to))
                .sorted(LATEST_FIRST)
                .toList();
    }

    public int appendTransactions(
            MockCardCompany company,
            String cardToken,
            List<MockTransactionRecord> records
    ) {
        CopyOnWriteArrayList<MockTransactionRecord> list =
                transactions.computeIfAbsent(storeKey(company, cardToken), k -> new CopyOnWriteArrayList<>());
        list.addAll(records);
        return records.size();
    }

    public FaultInjectionPolicy getFaultPolicy(MockCardCompany company) {
        return faultPolicies.getOrDefault(company, FaultInjectionPolicy.normal());
    }

    public Map<MockCardCompany, FaultInjectionPolicy> getAllFaultPolicies() {
        return Map.copyOf(faultPolicies);
    }

    public void updateFaultPolicy(MockCardCompany company, FaultInjectionPolicy policy) {
        faultPolicies.put(company, policy);
    }

    public void resetFaultPolicies() {
        faultPolicies.put(MockCardCompany.CARD_A, FaultInjectionPolicy.normal());
        faultPolicies.put(MockCardCompany.CARD_B, FaultInjectionPolicy.normal());
    }

    private static String storeKey(MockCardCompany company, String cardToken) {
        return company.name() + ":" + cardToken;
    }

    private static List<MockTransactionRecord> buildSeedCardATransactions() {
        Instant base = Instant.parse("2026-12-03T09:00:00Z");
        List<MockTransactionRecord> list = new ArrayList<>();
        list.add(new MockTransactionRecord("CA-20261203-0001", "스타벅스 강남점", "FOOD", 6_500L, "KRW", "APPROVED", base.minus(1, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CA-20261203-0002", "GS25 역삼점", "FOOD", 4_800L, "KRW", "APPROVED", base.minus(3, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CA-20261203-0003", "카카오택시", "TRANSPORT", 14_200L, "KRW", "APPROVED", base.minus(6, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CA-20261203-0004", "쿠팡 로켓배송", "SHOPPING", 58_900L, "KRW", "APPROVED", base.minus(12, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CA-20261203-0005", "배달의민족", "FOOD", 24_500L, "KRW", "APPROVED", base.minus(18, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CA-20261203-0006", "CGV 용산아이파크몰", "ENTERTAINMENT", 32_000L, "KRW", "APPROVED", base.minus(24, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CA-20261203-0007", "서울아산약국", "HEALTH", 12_300L, "KRW", "APPROVED", base.minus(30, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CA-20261203-0008", "한국전력공사", "UTILITY", 67_400L, "KRW", "APPROVED", base.minus(48, ChronoUnit.HOURS)));
        // 이상거래 탐지 테스트용: 고액 결제 및 심야/단시간 반복 패턴 포함
        list.add(new MockTransactionRecord("CA-20261203-0009", "럭셔리 온라인몰", "SHOPPING", 1_850_000L, "KRW", "APPROVED", base.minus(50, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CA-20261203-0010", "해외 게임스토어", "ENTERTAINMENT", 99_000L, "KRW", "APPROVED", Instant.parse("2026-12-01T18:10:00Z")));
        list.add(new MockTransactionRecord("CA-20261203-0011", "해외 게임스토어", "ENTERTAINMENT", 99_000L, "KRW", "APPROVED", Instant.parse("2026-12-01T18:11:00Z")));
        list.add(new MockTransactionRecord("CA-20261203-0012", "해외 게임스토어", "ENTERTAINMENT", 99_000L, "KRW", "APPROVED", Instant.parse("2026-12-01T18:12:00Z")));
        return list;
    }

    private static List<MockTransactionRecord> buildSeedCardBTransactions() {
        Instant base = Instant.parse("2026-12-03T08:00:00Z");
        List<MockTransactionRecord> list = new ArrayList<>();
        list.add(new MockTransactionRecord("CB-20261203-1001", "이마트 성수점", "FOOD", 84_300L, "KRW", "APPROVED", base.minus(2, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CB-20261203-1002", "티머니 지하철", "TRANSPORT", 1_500L, "KRW", "APPROVED", base.minus(5, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CB-20261203-1003", "무신사 스토어", "SHOPPING", 129_000L, "KRW", "APPROVED", base.minus(10, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CB-20261203-1004", "무신사 스토어", "SHOPPING", 129_000L, "KRW", "CANCELED", base.minus(9, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CB-20261203-1005", "넷플릭스 코리아", "ENTERTAINMENT", 17_000L, "KRW", "APPROVED", base.minus(20, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CB-20261203-1006", "SK텔레콤 통신요금", "UTILITY", 55_000L, "KRW", "APPROVED", base.minus(36, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CB-20261203-1007", "올리브영 명동점", "SHOPPING", 41_200L, "KRW", "APPROVED", base.minus(40, ChronoUnit.HOURS)));
        list.add(new MockTransactionRecord("CB-20261203-1008", "교보문고 광화문점", "ETC", 28_000L, "KRW", "APPROVED", base.minus(60, ChronoUnit.HOURS)));
        return list;
    }
}
