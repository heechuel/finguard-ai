package com.finguard.coreapi.domain.transaction.service;

import com.finguard.coreapi.domain.transaction.dto.CategorySpendingResponse;
import com.finguard.coreapi.domain.transaction.dto.MonthlySpendingSummaryResponse;
import com.finguard.coreapi.domain.transaction.dto.PeriodCategorySummaryResponse;
import com.finguard.coreapi.domain.transaction.dto.TransactionPageResponse;
import com.finguard.coreapi.domain.transaction.dto.TransactionSearchCondition;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import com.finguard.coreapi.domain.transaction.repository.TransactionQueryRepository.CategoryAggregation;
import com.finguard.coreapi.domain.transaction.repository.TransactionQueryRepository.StatusAggregation;
import com.finguard.coreapi.domain.transaction.repository.TransactionRepository;
import com.finguard.coreapi.global.error.BusinessException;
import com.finguard.coreapi.global.error.ErrorCode;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 거래내역 동적 필터 조회 및 월별·기간별 지출 집계 읽기 전용 서비스.
 */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class TransactionQueryService {

    private static final int MAX_PAGE_SIZE = 100;

    private final TransactionRepository transactionRepository;

    public TransactionPageResponse searchTransactions(
            Long userId,
            TransactionSearchCondition condition,
            int page,
            int size
    ) {
        validatePaging(page, size);
        validateSearchCondition(condition);
        return transactionRepository.searchTransactions(userId, condition, page, size);
    }

    public MonthlySpendingSummaryResponse getMonthlySummary(Long userId, String month) {
        YearMonth yearMonth = parseYearMonth(month);
        Instant periodFrom = yearMonth.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant periodToExclusive = yearMonth.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        List<StatusAggregation> statusAggregations =
                transactionRepository.aggregateByStatus(userId, periodFrom, periodToExclusive);

        long totalApprovedAmount = 0L;
        long totalApprovedCount = 0L;
        long totalCanceledAmount = 0L;
        long totalCanceledCount = 0L;

        for (StatusAggregation agg : statusAggregations) {
            if (agg.status() == TransactionStatus.APPROVED) {
                totalApprovedAmount = agg.safeAmount();
                totalApprovedCount = agg.safeCount();
            } else if (agg.status() == TransactionStatus.CANCELED) {
                totalCanceledAmount = agg.safeAmount();
                totalCanceledCount = agg.safeCount();
            }
        }

        List<CategoryAggregation> categoryAggregations =
                transactionRepository.aggregateApprovedByCategory(userId, periodFrom, periodToExclusive);
        List<CategorySpendingResponse> categories = toCategoryResponses(categoryAggregations, totalApprovedAmount);

        return new MonthlySpendingSummaryResponse(
                yearMonth.toString(),
                periodFrom,
                periodToExclusive,
                totalApprovedAmount,
                totalApprovedCount,
                totalCanceledAmount,
                totalCanceledCount,
                categories
        );
    }

    public PeriodCategorySummaryResponse getPeriodCategorySummary(
            Long userId,
            Instant from,
            Instant toExclusive
    ) {
        if (from == null || toExclusive == null || !from.isBefore(toExclusive)) {
            throw new BusinessException(
                    ErrorCode.INVALID_INPUT_VALUE,
                    "조회 기간(from, to)이 올바르지 않습니다. from은 to보다 이전 시각이어야 합니다."
            );
        }

        List<CategoryAggregation> aggregations =
                transactionRepository.aggregateApprovedByCategory(userId, from, toExclusive);

        long totalApprovedAmount = aggregations.stream()
                .mapToLong(CategoryAggregation::safeAmount)
                .sum();
        long totalApprovedCount = aggregations.stream()
                .mapToLong(CategoryAggregation::safeCount)
                .sum();

        List<CategorySpendingResponse> categories = toCategoryResponses(aggregations, totalApprovedAmount);

        return new PeriodCategorySummaryResponse(
                from,
                toExclusive,
                totalApprovedAmount,
                totalApprovedCount,
                categories
        );
    }

    private static List<CategorySpendingResponse> toCategoryResponses(
            List<CategoryAggregation> aggregations,
            long totalApprovedAmount
    ) {
        return aggregations.stream()
                .map(agg -> new CategorySpendingResponse(
                        agg.category(),
                        agg.safeAmount(),
                        agg.safeCount(),
                        calculateRatioPercent(agg.safeAmount(), totalApprovedAmount)
                ))
                .toList();
    }

    private static double calculateRatioPercent(long amount, long totalAmount) {
        if (totalAmount <= 0L || amount <= 0L) {
            return 0.0;
        }
        return Math.round((amount * 1000.0) / totalAmount) / 10.0;
    }

    private static void validatePaging(int page, int size) {
        if (page < 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE, "page는 0 이상이어야 합니다.");
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new BusinessException(
                    ErrorCode.INVALID_INPUT_VALUE,
                    "size는 1 이상 " + MAX_PAGE_SIZE + " 이하이어야 합니다."
            );
        }
    }

    private static void validateSearchCondition(TransactionSearchCondition condition) {
        if (condition.from() != null && condition.to() != null && condition.from().isAfter(condition.to())) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE, "조회 시작 시각(from)은 종료 시각(to) 이전이어야 합니다.");
        }
        if (condition.minAmount() != null && condition.minAmount() < 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE, "최소 금액(minAmount)은 0 이상이어야 합니다.");
        }
        if (condition.maxAmount() != null && condition.maxAmount() < 0) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE, "최대 금액(maxAmount)은 0 이상이어야 합니다.");
        }
        if (condition.minAmount() != null && condition.maxAmount() != null
                && condition.minAmount() > condition.maxAmount()) {
            throw new BusinessException(
                    ErrorCode.INVALID_INPUT_VALUE,
                    "최소 금액(minAmount)은 최대 금액(maxAmount) 이하이어야 합니다."
            );
        }
    }

    private static YearMonth parseYearMonth(String month) {
        if (month == null || month.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE, "조회 월(month)은 YYYY-MM 형식의 필수값입니다.");
        }
        try {
            return YearMonth.parse(month.trim());
        } catch (DateTimeParseException ex) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE, "조회 월(month)은 YYYY-MM 형식이어야 합니다.");
        }
    }
}
