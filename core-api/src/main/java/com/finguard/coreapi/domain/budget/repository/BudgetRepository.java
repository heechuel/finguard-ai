package com.finguard.coreapi.domain.budget.repository;

import com.finguard.coreapi.domain.budget.entity.Budget;
import com.finguard.coreapi.domain.budget.entity.BudgetCategory;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 월별·카테고리별 지출 예산 JPA 리포지토리.
 */
public interface BudgetRepository extends JpaRepository<Budget, Long> {

    Optional<Budget> findByUserIdAndBudgetMonthAndCategory(
            Long userId,
            String budgetMonth,
            BudgetCategory category
    );

    List<Budget> findAllByUserIdAndBudgetMonthOrderByCategoryAsc(Long userId, String budgetMonth);

    Optional<Budget> findByIdAndUserId(Long id, Long userId);
}
