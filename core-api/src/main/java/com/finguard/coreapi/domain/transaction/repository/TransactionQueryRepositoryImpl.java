package com.finguard.coreapi.domain.transaction.repository;

import static com.finguard.coreapi.domain.card.entity.QCardConnection.cardConnection;
import static com.finguard.coreapi.domain.transaction.entity.QTransaction.transaction;

import com.finguard.coreapi.domain.transaction.dto.TransactionCursorPageResponse;
import com.finguard.coreapi.domain.transaction.dto.TransactionPageResponse;
import com.finguard.coreapi.domain.transaction.dto.TransactionSearchCondition;
import com.finguard.coreapi.domain.transaction.dto.TransactionSummaryResponse;
import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import com.querydsl.core.types.Projections;
import com.querydsl.core.types.dsl.BooleanExpression;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.time.Instant;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

/**
 * QueryDSL 기반 거래내역 조회·집계 구현체.
 *
 * <p>인덱스 친화적 설계 원칙:
 * <ul>
 *   <li>{@code transacted_at} 컬럼을 함수({@code DATE_FORMAT} 등)로 가공하지 않고 UTC 반열린 구간({@code >= from AND < to})으로 조회해
 *       3주차 V2 복합·커버링 인덱스 적용 시 즉시 Range Scan을 탈 수 있도록 보장한다.</li>
 *   <li>목록 조회는 {@code card_connections}와 단일 JOIN + {@code Projections.constructor}로 N+1을 차단한다.</li>
 *   <li>딥 페이지 성능 확보를 위해 복합 커서 {@code (transacted_at, id)} 기반 Keyset(No-Offset) 페이징을 제공한다.</li>
 * </ul>
 */
@Repository
@RequiredArgsConstructor
public class TransactionQueryRepositoryImpl implements TransactionQueryRepository {

    private final JPAQueryFactory queryFactory;

    @Override
    public TransactionPageResponse searchTransactions(
            Long userId,
            TransactionSearchCondition condition,
            int page,
            int size
    ) {
        BooleanExpression[] predicates = buildSearchPredicates(userId, condition);

        Long totalResult = queryFactory
                .select(transaction.id.count())
                .from(transaction)
                .where(predicates)
                .fetchOne();
        long totalElements = totalResult == null ? 0L : totalResult;

        if (totalElements == 0L || (long) page * size >= totalElements) {
            return TransactionPageResponse.of(List.of(), page, size, totalElements);
        }

        List<TransactionSummaryResponse> items = queryFactory
                .select(Projections.constructor(
                        TransactionSummaryResponse.class,
                        transaction.id,
                        cardConnection.id,
                        cardConnection.cardCompany,
                        cardConnection.cardAlias,
                        transaction.externalTxId,
                        transaction.merchantName,
                        transaction.category,
                        transaction.amount,
                        transaction.currency,
                        transaction.status,
                        transaction.transactedAt
                ))
                .from(transaction)
                .join(transaction.cardConnection, cardConnection)
                .where(predicates)
                .orderBy(transaction.transactedAt.desc(), transaction.id.desc())
                .offset((long) page * size)
                .limit(size)
                .fetch();

        return TransactionPageResponse.of(items, page, size, totalElements);
    }

    @Override
    public TransactionCursorPageResponse searchTransactionsByCursor(
            Long userId,
            TransactionSearchCondition condition,
            Instant cursorTransactedAt,
            Long cursorId,
            int size
    ) {
        BooleanExpression[] basePredicates = buildSearchPredicates(userId, condition);
        BooleanExpression cursorPredicate = buildCursorPredicate(cursorTransactedAt, cursorId);

        List<TransactionSummaryResponse> fetched = queryFactory
                .select(Projections.constructor(
                        TransactionSummaryResponse.class,
                        transaction.id,
                        cardConnection.id,
                        cardConnection.cardCompany,
                        cardConnection.cardAlias,
                        transaction.externalTxId,
                        transaction.merchantName,
                        transaction.category,
                        transaction.amount,
                        transaction.currency,
                        transaction.status,
                        transaction.transactedAt
                ))
                .from(transaction)
                .join(transaction.cardConnection, cardConnection)
                .where(basePredicates)
                .where(cursorPredicate)
                .orderBy(transaction.transactedAt.desc(), transaction.id.desc())
                .limit(size + 1L)
                .fetch();

        return TransactionCursorPageResponse.of(fetched, size);
    }

    private BooleanExpression buildCursorPredicate(Instant cursorTransactedAt, Long cursorId) {
        if (cursorTransactedAt == null || cursorId == null) {
            return null;
        }
        return transaction.transactedAt.loe(cursorTransactedAt)
                .and(transaction.transactedAt.lt(cursorTransactedAt)
                        .or(transaction.id.lt(cursorId)));
    }

    @Override
    public List<CategoryAggregation> aggregateApprovedByCategory(
            Long userId,
            Instant periodFrom,
            Instant periodToExclusive
    ) {
        return queryFactory
                .select(Projections.constructor(
                        CategoryAggregation.class,
                        transaction.category,
                        transaction.amount.sum(),
                        transaction.id.count()
                ))
                .from(transaction)
                .where(
                        transaction.user.id.eq(userId),
                        transaction.status.eq(TransactionStatus.APPROVED),
                        transactedAtGoe(periodFrom),
                        transactedAtLt(periodToExclusive)
                )
                .groupBy(transaction.category)
                .orderBy(transaction.amount.sum().desc())
                .fetch();
    }

    @Override
    public List<StatusAggregation> aggregateByStatus(
            Long userId,
            Instant periodFrom,
            Instant periodToExclusive
    ) {
        return queryFactory
                .select(Projections.constructor(
                        StatusAggregation.class,
                        transaction.status,
                        transaction.amount.sum(),
                        transaction.id.count()
                ))
                .from(transaction)
                .where(
                        transaction.user.id.eq(userId),
                        transaction.status.in(TransactionStatus.APPROVED, TransactionStatus.CANCELED),
                        transactedAtGoe(periodFrom),
                        transactedAtLt(periodToExclusive)
                )
                .groupBy(transaction.status)
                .fetch();
    }

    @Override
    public long sumApprovedAmount(
            Long userId,
            TransactionCategory category,
            Instant periodFrom,
            Instant periodToExclusive
    ) {
        Long sum = queryFactory
                .select(transaction.amount.sum())
                .from(transaction)
                .where(
                        transaction.user.id.eq(userId),
                        transaction.status.eq(TransactionStatus.APPROVED),
                        categoryEq(category),
                        transactedAtGoe(periodFrom),
                        transactedAtLt(periodToExclusive)
                )
                .fetchOne();
        return sum == null ? 0L : sum;
    }

    private BooleanExpression[] buildSearchPredicates(Long userId, TransactionSearchCondition condition) {
        return new BooleanExpression[]{
                transaction.user.id.eq(userId),
                transactedAtGoe(condition.from()),
                transactedAtLoe(condition.to()),
                categoryEq(condition.category()),
                cardConnectionIdEq(condition.cardConnectionId()),
                statusEq(condition.status()),
                merchantContains(condition.merchantKeyword()),
                amountGoe(condition.minAmount()),
                amountLoe(condition.maxAmount())
        };
    }

    private BooleanExpression transactedAtGoe(Instant from) {
        return from == null ? null : transaction.transactedAt.goe(from);
    }

    private BooleanExpression transactedAtLoe(Instant to) {
        return to == null ? null : transaction.transactedAt.loe(to);
    }

    private BooleanExpression transactedAtLt(Instant toExclusive) {
        return toExclusive == null ? null : transaction.transactedAt.lt(toExclusive);
    }

    private BooleanExpression categoryEq(TransactionCategory category) {
        return category == null ? null : transaction.category.eq(category);
    }

    private BooleanExpression cardConnectionIdEq(Long cardConnectionId) {
        return cardConnectionId == null ? null : transaction.cardConnection.id.eq(cardConnectionId);
    }

    private BooleanExpression statusEq(TransactionStatus status) {
        return status == null ? null : transaction.status.eq(status);
    }

    private BooleanExpression merchantContains(String keyword) {
        if (keyword == null || keyword.isBlank()) {
            return null;
        }
        String escaped = escapeLikeWildcards(keyword.trim().toLowerCase(java.util.Locale.ROOT));
        return transaction.merchantName.lower().like("%" + escaped + "%", '!');
    }

    private static String escapeLikeWildcards(String raw) {
        return raw
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }

    private BooleanExpression amountGoe(Long minAmount) {
        return minAmount == null ? null : transaction.amount.goe(minAmount);
    }

    private BooleanExpression amountLoe(Long maxAmount) {
        return maxAmount == null ? null : transaction.amount.loe(maxAmount);
    }
}
