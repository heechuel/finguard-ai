package com.finguard.coreapi.domain.budget.entity;

import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.global.entity.BaseTimeEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 월별·카테고리별 지출 예산 엔티티 ({@code budgets}).
 */
@Getter
@Entity
@Table(
        name = "budgets",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_budgets_user_month_category",
                        columnNames = {"user_id", "budget_month", "category"}
                )
        }
)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Budget extends BaseTimeEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "budget_month", nullable = false, length = 7)
    private String budgetMonth;

    @Enumerated(EnumType.STRING)
    @Column(name = "category", nullable = false, length = 30)
    private BudgetCategory category;

    @Column(name = "limit_amount", nullable = false)
    private long limitAmount;

    @Column(name = "alert_threshold_percent", nullable = false)
    private int alertThresholdPercent;

    private Budget(
            User user,
            String budgetMonth,
            BudgetCategory category,
            long limitAmount,
            int alertThresholdPercent
    ) {
        validateLimitAndThreshold(limitAmount, alertThresholdPercent);
        this.user = user;
        this.budgetMonth = budgetMonth;
        this.category = category;
        this.limitAmount = limitAmount;
        this.alertThresholdPercent = alertThresholdPercent;
    }

    public static Budget create(
            User user,
            String budgetMonth,
            BudgetCategory category,
            long limitAmount,
            int alertThresholdPercent
    ) {
        return new Budget(user, budgetMonth, category, limitAmount, alertThresholdPercent);
    }

    public void updateLimit(long limitAmount, int alertThresholdPercent) {
        validateLimitAndThreshold(limitAmount, alertThresholdPercent);
        this.limitAmount = limitAmount;
        this.alertThresholdPercent = alertThresholdPercent;
    }

    private static void validateLimitAndThreshold(long limitAmount, int alertThresholdPercent) {
        if (limitAmount <= 0) {
            throw new IllegalArgumentException("예산 한도 금액은 0보다 커야 합니다.");
        }
        if (alertThresholdPercent < 1 || alertThresholdPercent > 100) {
            throw new IllegalArgumentException("알림 임계치는 1~100 사이여야 합니다.");
        }
    }
}
