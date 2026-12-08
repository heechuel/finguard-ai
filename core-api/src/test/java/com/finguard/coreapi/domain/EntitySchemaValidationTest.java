package com.finguard.coreapi.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.finguard.coreapi.domain.alert.entity.Alert;
import com.finguard.coreapi.domain.alert.entity.AlertSeverity;
import com.finguard.coreapi.domain.alert.entity.AlertStatus;
import com.finguard.coreapi.domain.alert.entity.AlertType;
import com.finguard.coreapi.domain.budget.entity.Budget;
import com.finguard.coreapi.domain.budget.entity.BudgetCategory;
import com.finguard.coreapi.domain.card.entity.CardCompany;
import com.finguard.coreapi.domain.card.entity.CardConnection;
import com.finguard.coreapi.domain.notification.entity.NotificationChannel;
import com.finguard.coreapi.domain.notification.entity.NotificationRetry;
import com.finguard.coreapi.domain.notification.entity.NotificationStatus;
import com.finguard.coreapi.domain.transaction.entity.Transaction;
import com.finguard.coreapi.domain.transaction.entity.TransactionCategory;
import com.finguard.coreapi.domain.transaction.entity.TransactionStatus;
import com.finguard.coreapi.domain.user.entity.User;
import com.finguard.coreapi.global.config.JpaAuditingConfig;
import com.finguard.coreapi.global.config.QuerydslConfig;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Testcontainers(MySQL 8.0) 환경에서 Flyway V1__init.sql과 6개 JPA 엔티티 간의
 * Hibernate {@code ddl-auto: validate} 정합성 및 영속성/Auditing 동작을 검증한다.
 */
@DataJpaTest
@Testcontainers
@Import({JpaAuditingConfig.class, QuerydslConfig.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.properties.hibernate.jdbc.time_zone=UTC",
        "spring.flyway.enabled=true",
        "spring.flyway.locations=classpath:db/migration"
})
class EntitySchemaValidationTest {

    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("finguard_test")
            .withUsername("test")
            .withPassword("test")
            .withCommand(
                    "--character-set-server=utf8mb4",
                    "--collation-server=utf8mb4_0900_ai_ci",
                    "--default-time-zone=+00:00"
            );

    @Autowired
    private EntityManager em;

    @Test
    @DisplayName("Flyway V1 스키마와 6개 JPA 엔티티 매핑이 ddl-auto: validate 및 영속화·조회를 통과한다")
    void allSixEntitiesPersistAndValidateAgainstFlywaySchema() {
        Instant now = Instant.parse("2026-12-03T10:00:00Z");

        // 1. User
        User user = User.create("tester@finguard.ai", "$2a$10$dummyBcryptHashValue", "테스터");
        em.persist(user);

        // 2. CardConnection
        CardConnection cardConnection = CardConnection.connect(
                user,
                CardCompany.CARD_A,
                "생활비 카드",
                "1234-****-****-5678",
                "enc_base64_dummy_ciphertext",
                "a".repeat(64)
        );
        em.persist(cardConnection);

        // 3. Transaction
        Transaction transaction = Transaction.create(
                user,
                cardConnection,
                "EXT-TX-20261203-0001",
                "스타벅스 강남점",
                TransactionCategory.FOOD,
                15_500L,
                "KRW",
                TransactionStatus.APPROVED,
                now
        );
        em.persist(transaction);

        // 4. Budget
        Budget budget = Budget.create(user, "2026-12", BudgetCategory.FOOD, 500_000L, 80);
        em.persist(budget);

        // 5. Alert
        Alert alert = Alert.create(
                user,
                transaction,
                AlertType.ANOMALY_HIGH_AMOUNT,
                AlertSeverity.WARNING,
                "고액 결제 감지",
                "평소 평균 대비 높은 금액의 결제가 감지되었습니다."
        );
        em.persist(alert);

        // 6. NotificationRetry
        NotificationRetry retry = NotificationRetry.create(alert, NotificationChannel.EMAIL, now.plusSeconds(60));
        em.persist(retry);

        em.flush();
        em.clear();

        // DB 재조회 검증 (엔티티 매핑 + Auditing + Enum + Instant + 연관관계)
        User foundUser = em.find(User.class, user.getId());
        CardConnection foundCard = em.find(CardConnection.class, cardConnection.getId());
        Transaction foundTx = em.find(Transaction.class, transaction.getId());
        Budget foundBudget = em.find(Budget.class, budget.getId());
        Alert foundAlert = em.find(Alert.class, alert.getId());
        NotificationRetry foundRetry = em.find(NotificationRetry.class, retry.getId());

        assertThat(foundUser.getCreatedAt()).isNotNull();
        assertThat(foundUser.getUpdatedAt()).isNotNull();
        assertThat(foundCard.getCardCompany()).isEqualTo(CardCompany.CARD_A);
        assertThat(foundTx.getAmount()).isEqualTo(15_500L);
        assertThat(foundTx.getTransactedAt()).isEqualTo(now);
        assertThat(foundBudget.getBudgetMonth()).isEqualTo("2026-12");
        assertThat(foundAlert.getStatus()).isEqualTo(AlertStatus.UNREAD);
        assertThat(foundRetry.getStatus()).isEqualTo(NotificationStatus.PENDING);
        assertThat(foundRetry.getMaxRetries()).isEqualTo(3);
    }
}
