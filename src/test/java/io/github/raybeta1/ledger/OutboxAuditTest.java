package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.web.OutboxAuditController;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxAuditTest extends IntegrationTest {
    @Autowired OutboxAuditController audit;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void reportsOnlyTransferPostedBacklogAndIgnoresPublishedAge() {
        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var before = audit.verify();
            insert(UUID.randomUUID(), "Transfer", "TransferPosted", 3600, false);
            insert(UUID.randomUUID(), "Transfer", "TransferPosted", 86400, true);
            insert(UUID.randomUUID(), "Other", "TransferPosted", 172800, false);
            insert(UUID.randomUUID(), "Transfer", "Other", 172800, false);
            var after = audit.verify();
            assertThat(after.pending()).isEqualTo(before.pending() + 1);
            assertThat(after.published()).isEqualTo(before.published() + 1);
            assertThat(after.oldestPendingAgeSeconds()).isBetween(3599.0, 3660.0);
        });
    }

    private TransactionTemplate snapshot() {
        var tx = new TransactionTemplate(transactions);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return tx;
    }

    private void insert(UUID aggregateId, String aggregate, String event, int ageSeconds, boolean published) {
        jdbc.update("""
                insert into outbox_events
                    (id, aggregate_type, aggregate_id, event_type, payload, created_at, published_at)
                values (?, ?, ?, ?, '{}', statement_timestamp() - (? * interval '1 second'),
                        case when ? then statement_timestamp() else null end)
                """, UUID.randomUUID(), aggregate, aggregateId, event, ageSeconds, published);
    }
}
