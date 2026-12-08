package com.finguard.coreapi.domain.alert.service;

import com.finguard.coreapi.domain.alert.dto.AlertAnalysisResponse;
import com.finguard.coreapi.domain.alert.dto.AlertResponse;
import com.finguard.coreapi.domain.alert.entity.Alert;
import com.finguard.coreapi.domain.alert.entity.AlertSeverity;
import com.finguard.coreapi.domain.alert.entity.AlertType;
import com.finguard.coreapi.domain.alert.repository.AlertRepository;
import com.finguard.coreapi.domain.budget.dto.BudgetStatusResponse;
import com.finguard.coreapi.domain.budget.dto.BudgetUsageStatus;
import com.finguard.coreapi.domain.budget.entity.Budget;
import com.finguard.coreapi.domain.budget.entity.BudgetCategory;
import com.finguard.coreapi.domain.budget.repository.BudgetRepository;
import com.finguard.coreapi.domain.budget.service.BudgetService;
import com.finguard.coreapi.domain.notification.entity.NotificationChannel;
import com.finguard.coreapi.domain.notification.entity.NotificationRetry;
import com.finguard.coreapi.domain.notification.repository.NotificationRetryRepository;
import com.finguard.coreapi.domain.notification.service.NotificationCreatedEvent;
import com.finguard.coreapi.domain.transaction.entity.Transaction;
import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import com.finguard.coreapi.domain.transaction.repository.TransactionQueryRepository.CategoryAggregation;
import com.finguard.coreapi.domain.transaction.repository.TransactionRepository;
import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.domain.user.entity.UserStatus;
import com.finguard.coreapi.domain.user.repository.UserRepository;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 규칙 기반 이상거래 탐지(고액 결제·단시간 반복·심야 지출) 및 월별 예산 경고/초과 판단 서비스.
 *
 * <p>생성된 모든 알림은 동일 DB 트랜잭션 내에서 {@link NotificationRetry} 큐 테이블에 적재하고,
 * 커밋 이후 {@code @Async} 리스너({@link NotificationCreatedEvent})로 비동기 발송을 트리거한다.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@EnableConfigurationProperties(DetectionProperties.class)
public class AlertDetectionService {

    private static final ZoneId KST_ZONE = ZoneId.of("Asia/Seoul");

    private final TransactionRepository transactionRepository;
    private final BudgetRepository budgetRepository;
    private final AlertRepository alertRepository;
    private final NotificationRetryRepository notificationRetryRepository;
    private final UserRepository userRepository;
    private final DetectionProperties properties;
    private final ApplicationEventPublisher eventPublisher;

    @Transactional
    public AlertAnalysisResponse analyzeUserSpending(
            Long userId,
            String requestedMonth,
            Instant requestedFrom,
            Instant requestedTo
    ) {
        if (requestedFrom != null && requestedTo != null && !requestedFrom.isBefore(requestedTo)) {
            throw new BusinessException(
                    ErrorCode.INVALID_INPUT_VALUE,
                    "분석 시작 시각(from)은 종료 시각(to)보다 이전이어야 합니다."
            );
        }

        YearMonth targetMonth = (requestedMonth != null && !requestedMonth.isBlank())
                ? BudgetService.parseYearMonth(requestedMonth)
                : YearMonth.now(ZoneOffset.UTC);

        Instant monthStart = targetMonth.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant monthEndExclusive = targetMonth.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        Instant txFrom = requestedFrom != null ? requestedFrom : monthStart;
        Instant txToExclusive = requestedTo != null ? requestedTo : monthEndExclusive;

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.USER_INACTIVE);
        }

        List<Transaction> approvedTransactions = transactionRepository
                .findAllByUserIdAndStatusAndTransactedAtGreaterThanEqualAndTransactedAtLessThanOrderByTransactedAtAsc(
                        userId,
                        TransactionStatus.APPROVED,
                        txFrom,
                        txToExclusive
                );

        List<Alert> createdAnomalies = detectAnomalies(user, approvedTransactions);
        List<Alert> createdBudgetAlerts = evaluateBudgets(user, targetMonth, monthStart, monthEndExclusive);

        List<Alert> allCreated = new ArrayList<>(createdAnomalies.size() + createdBudgetAlerts.size());
        allCreated.addAll(createdAnomalies);
        allCreated.addAll(createdBudgetAlerts);

        List<AlertResponse> responses = allCreated.stream()
                .map(AlertResponse::from)
                .toList();

        return new AlertAnalysisResponse(
                targetMonth.toString(),
                approvedTransactions.size(),
                createdAnomalies.size(),
                createdBudgetAlerts.size(),
                responses
        );
    }

    /**
     * 카드 거래내역 동기화 완료 후 해당 동기화 구간에 대해 이상거래 탐지 및 예산 평가를 자동 실행한다.
     */
    @Transactional
    public void analyzeAfterSync(Long userId, Instant syncedFrom, Instant syncedTo) {
        YearMonth targetMonth = YearMonth.from(syncedTo.atZone(ZoneOffset.UTC));
        Instant from = syncedFrom != null
                ? syncedFrom.minus(Duration.ofMinutes(properties.rapidRepeatWindowMinutes()))
                : targetMonth.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant toExclusive = syncedTo.plusSeconds(1);

        AlertAnalysisResponse result = analyzeUserSpending(userId, targetMonth.toString(), from, toExclusive);
        if (!result.createdAlerts().isEmpty()) {
            log.info("동기화 후 알림 자동 생성 완료: userId={}, anomalyAlerts={}, budgetAlerts={}",
                    userId, result.createdAnomalyAlertCount(), result.createdBudgetAlertCount());
        }
    }

    private List<Alert> detectAnomalies(User user, List<Transaction> approvedTransactions) {
        List<Alert> created = new ArrayList<>();
        Map<String, Deque<Instant>> merchantWindows = new HashMap<>();
        Duration windowDuration = Duration.ofMinutes(properties.rapidRepeatWindowMinutes());

        for (Transaction tx : approvedTransactions) {
            // 1. 단건 고액 결제 탐지
            if (tx.getAmount() >= properties.highAmountThreshold()) {
                createTransactionAlertIfAbsent(
                        user,
                        tx,
                        AlertType.ANOMALY_HIGH_AMOUNT,
                        AlertSeverity.CRITICAL,
                        "고액 결제 이상거래 감지",
                        String.format(
                                "'%s'에서 %s원 고액 결제가 감지되었습니다. (기준: %s원 이상)",
                                tx.getMerchantName(),
                                formatKrw(tx.getAmount()),
                                formatKrw(properties.highAmountThreshold())
                        )
                ).ifPresent(created::add);
            }

            // 2. 심야 시간대(KST 기준) 이상 지출 탐지
            int kstHour = tx.getTransactedAt().atZone(KST_ZONE).getHour();
            if (isNightHour(kstHour) && tx.getAmount() >= properties.nightMinAmount()) {
                createTransactionAlertIfAbsent(
                        user,
                        tx,
                        AlertType.ANOMALY_NIGHT_SPEND,
                        AlertSeverity.WARNING,
                        "심야 시간대 결제 감지",
                        String.format(
                                "심야 시간대(KST %02d시) '%s'에서 %s원 결제가 감지되었습니다.",
                                kstHour,
                                tx.getMerchantName(),
                                formatKrw(tx.getAmount())
                        )
                ).ifPresent(created::add);
            }

            // 3. 동일 가맹점 단시간 반복 결제 슬라이딩 윈도우 O(N) 탐지
            Deque<Instant> window = merchantWindows.computeIfAbsent(tx.getMerchantName(), k -> new ArrayDeque<>());
            Instant cutoff = tx.getTransactedAt().minus(windowDuration);
            while (!window.isEmpty() && window.peekFirst().isBefore(cutoff)) {
                window.pollFirst();
            }
            window.addLast(tx.getTransactedAt());

            if (window.size() >= properties.rapidRepeatMinCount()) {
                createTransactionAlertIfAbsent(
                        user,
                        tx,
                        AlertType.ANOMALY_RAPID_REPEAT,
                        AlertSeverity.CRITICAL,
                        "단시간 반복 결제 이상거래 감지",
                        String.format(
                                "'%s'에서 %d분 이내 %d회 연속 결제가 감지되었습니다. (최근 결제 금액: %s원)",
                                tx.getMerchantName(),
                                properties.rapidRepeatWindowMinutes(),
                                window.size(),
                                formatKrw(tx.getAmount())
                        )
                ).ifPresent(created::add);
            }
        }
        return created;
    }

    private List<Alert> evaluateBudgets(
            User user,
            YearMonth targetMonth,
            Instant monthStart,
            Instant monthEndExclusive
    ) {
        String monthStr = targetMonth.toString();
        List<Budget> budgets = budgetRepository.findAllByUserIdAndBudgetMonthOrderByCategoryAsc(user.getId(), monthStr);
        if (budgets.isEmpty()) {
            return List.of();
        }

        List<CategoryAggregation> aggregations =
                transactionRepository.aggregateApprovedByCategory(user.getId(), monthStart, monthEndExclusive);

        Map<TransactionCategory, Long> spentByCategory = new EnumMap<>(TransactionCategory.class);
        long totalSpent = 0L;
        for (CategoryAggregation agg : aggregations) {
            long amount = agg.safeAmount();
            spentByCategory.put(agg.category(), amount);
            totalSpent += amount;
        }

        List<Alert> created = new ArrayList<>();
        for (Budget budget : budgets) {
            long spent = (budget.getCategory() == BudgetCategory.TOTAL)
                    ? totalSpent
                    : spentByCategory.getOrDefault(BudgetService.toTransactionCategory(budget.getCategory()), 0L);

            BudgetUsageStatus usageStatus = BudgetStatusResponse.evaluateStatus(
                    spent,
                    budget.getLimitAmount(),
                    budget.getAlertThresholdPercent()
            );

            if (usageStatus == BudgetUsageStatus.EXCEEDED) {
                String title = String.format("[%s][%s] 월 예산 한도 초과", monthStr, budget.getCategory().name());
                String message = String.format(
                        "%s %s 예산(%s원)을 초과했습니다. 현재 승인 지출: %s원",
                        monthStr,
                        budget.getCategory().name(),
                        formatKrw(budget.getLimitAmount()),
                        formatKrw(spent)
                );
                createBudgetAlertIfAbsent(user, AlertType.BUDGET_EXCEEDED, AlertSeverity.CRITICAL, title, message)
                        .ifPresent(created::add);
            } else if (usageStatus == BudgetUsageStatus.WARNING) {
                String title = String.format("[%s][%s] 월 예산 경고 임계치 도달", monthStr, budget.getCategory().name());
                String message = String.format(
                        "%s %s 예산(%s원)의 경고 임계치(%d%%)에 도달했습니다. 현재 승인 지출: %s원",
                        monthStr,
                        budget.getCategory().name(),
                        formatKrw(budget.getLimitAmount()),
                        budget.getAlertThresholdPercent(),
                        formatKrw(spent)
                );
                createBudgetAlertIfAbsent(user, AlertType.BUDGET_WARNING, AlertSeverity.WARNING, title, message)
                        .ifPresent(created::add);
            }
        }
        return created;
    }

    private java.util.Optional<Alert> createTransactionAlertIfAbsent(
            User user,
            Transaction transaction,
            AlertType alertType,
            AlertSeverity severity,
            String title,
            String message
    ) {
        if (alertRepository.existsByTransactionIdAndAlertType(transaction.getId(), alertType)) {
            return java.util.Optional.empty();
        }
        Alert savedAlert = alertRepository.save(Alert.create(user, transaction, alertType, severity, title, message));
        enqueueNotification(savedAlert);
        return java.util.Optional.of(savedAlert);
    }

    private java.util.Optional<Alert> createBudgetAlertIfAbsent(
            User user,
            AlertType alertType,
            AlertSeverity severity,
            String title,
            String message
    ) {
        if (alertRepository.existsByUserIdAndAlertTypeAndTitle(user.getId(), alertType, title)) {
            return java.util.Optional.empty();
        }
        Alert savedAlert = alertRepository.save(Alert.create(user, null, alertType, severity, title, message));
        enqueueNotification(savedAlert);
        return java.util.Optional.of(savedAlert);
    }

    private void enqueueNotification(Alert alert) {
        NotificationRetry retry = notificationRetryRepository.save(
                NotificationRetry.create(alert, NotificationChannel.PUSH, Instant.now())
        );
        eventPublisher.publishEvent(new NotificationCreatedEvent(retry.getId()));
    }

    private boolean isNightHour(int kstHour) {
        int start = properties.nightStartHourKst();
        int end = properties.nightEndHourKst();
        if (start < end) {
            return kstHour >= start && kstHour < end;
        }
        return kstHour >= start || kstHour < end;
    }

    private static String formatKrw(long amount) {
        return NumberFormat.getNumberInstance(Locale.KOREA).format(amount);
    }
}
