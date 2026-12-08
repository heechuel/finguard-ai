package com.finguard.coreapi.domain.budget.service;

import com.finguard.coreapi.domain.budget.dto.BudgetStatusResponse;
import com.finguard.coreapi.domain.budget.dto.BudgetUpsertRequest;
import com.finguard.coreapi.domain.budget.entity.Budget;
import com.finguard.coreapi.domain.budget.entity.BudgetCategory;
import com.finguard.coreapi.domain.budget.repository.BudgetRepository;
import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.repository.TransactionQueryRepository.CategoryAggregation;
import com.finguard.coreapi.domain.transaction.repository.TransactionRepository;
import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.domain.user.entity.UserStatus;
import com.finguard.coreapi.domain.user.repository.UserRepository;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 월별·카테고리별 예산 설정(Upsert)·조회·삭제 및 실지출 대비 진행률 계산 서비스.
 * 월 전체 예산 조회 시 카테고리별 지출 집계를 단일 QueryDSL GROUP BY로 수행해 N+1 쿼리를 방지한다.
 */
@Service
@RequiredArgsConstructor
public class BudgetService {

    private final BudgetRepository budgetRepository;
    private final TransactionRepository transactionRepository;
    private final UserRepository userRepository;

    @Transactional
    public BudgetStatusResponse upsertBudget(Long userId, BudgetUpsertRequest request) {
        YearMonth yearMonth = parseYearMonth(request.budgetMonth());
        String normalizedMonth = yearMonth.toString();
        int threshold = request.resolvedThresholdPercent();

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.USER_NOT_FOUND));
        if (user.getStatus() != UserStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.USER_INACTIVE);
        }

        Budget budget = budgetRepository
                .findByUserIdAndBudgetMonthAndCategory(userId, normalizedMonth, request.category())
                .map(existing -> {
                    existing.updateLimit(request.limitAmount(), threshold);
                    return existing;
                })
                .orElseGet(() -> budgetRepository.save(Budget.create(
                        user,
                        normalizedMonth,
                        request.category(),
                        request.limitAmount(),
                        threshold
                )));

        Instant periodFrom = yearMonth.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant periodToExclusive = yearMonth.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        TransactionCategory txCategory = toTransactionCategory(budget.getCategory());
        long spentAmount = transactionRepository.sumApprovedAmount(userId, txCategory, periodFrom, periodToExclusive);
        return BudgetStatusResponse.of(budget, spentAmount);
    }

    @Transactional(readOnly = true)
    public List<BudgetStatusResponse> getMonthlyBudgets(Long userId, String month) {
        YearMonth yearMonth = parseYearMonth(month);
        String normalizedMonth = yearMonth.toString();

        List<Budget> budgets = budgetRepository.findAllByUserIdAndBudgetMonthOrderByCategoryAsc(userId, normalizedMonth);
        if (budgets.isEmpty()) {
            return List.of();
        }

        Instant periodFrom = yearMonth.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant periodToExclusive = yearMonth.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        // 단일 GROUP BY 집계로 TOTAL 및 전 카테고리 지출을 한 번에 계산
        List<CategoryAggregation> aggregations =
                transactionRepository.aggregateApprovedByCategory(userId, periodFrom, periodToExclusive);

        Map<TransactionCategory, Long> spentByCategory = new EnumMap<>(TransactionCategory.class);
        long totalSpent = 0L;
        for (CategoryAggregation agg : aggregations) {
            long amount = agg.safeAmount();
            spentByCategory.put(agg.category(), amount);
            totalSpent += amount;
        }

        final long resolvedTotalSpent = totalSpent;
        return budgets.stream()
                .map(budget -> {
                    long spent = (budget.getCategory() == BudgetCategory.TOTAL)
                            ? resolvedTotalSpent
                            : spentByCategory.getOrDefault(toTransactionCategory(budget.getCategory()), 0L);
                    return BudgetStatusResponse.of(budget, spent);
                })
                .toList();
    }

    @Transactional
    public void deleteBudget(Long userId, Long budgetId) {
        Budget budget = budgetRepository.findByIdAndUserId(budgetId, userId)
                .orElseThrow(() -> new BusinessException(ErrorCode.BUDGET_NOT_FOUND));
        budgetRepository.delete(budget);
    }

    public static TransactionCategory toTransactionCategory(BudgetCategory budgetCategory) {
        if (budgetCategory == BudgetCategory.TOTAL) {
            return null;
        }
        return TransactionCategory.valueOf(budgetCategory.name());
    }

    public static YearMonth parseYearMonth(String month) {
        if (month == null || month.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE, "예산 대상 월(month)은 YYYY-MM 형식이어야 합니다.");
        }
        try {
            return YearMonth.parse(month.trim());
        } catch (DateTimeParseException ex) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE, "예산 대상 월(month)은 YYYY-MM 형식이어야 합니다.");
        }
    }
}
