package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.outbox.OutboxRepository;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxAgeTest extends IntegrationTest {
    @Autowired OutboxRepository outbox;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void reportsOldestUnpublishedAgeAndIgnoresOlderPublishedRows() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            status.setRollbackOnly();
            // These rows are uncommitted, so the live relay cannot publish them during the assertion.
            insert(172800, true);
            insert(3600, false);
            insert(30, false);

            assertThat(outbox.oldestPendingAgeSeconds()).isBetween(3599.0, 3660.0);
        });
    }

    @Test
    void simultaneousPendingRowsAreClaimedInStableIdOrder() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            status.setRollbackOnly();
            UUID first = UUID.fromString("00000000-0000-0000-0000-000000000001");
            UUID second = UUID.fromString("00000000-0000-0000-0000-000000000002");
            for (UUID id : java.util.List.of(second, first)) {
                jdbc.update("""
                        insert into outbox_events
                            (id, aggregate_type, aggregate_id, event_type, payload, created_at)
                        values (?, 'Transfer', ?, 'TransferPosted', '{}', '2000-01-01T00:00:00Z')
                        """, id, UUID.randomUUID());
            }
            assertThat(outbox.claimBatch(2)).extracting(io.github.raybeta1.ledger.outbox.OutboxEvent::getId)
                    .containsExactly(first, second);
        });
    }

    private void insert(int ageSeconds, boolean published) {
        jdbc.update("""
                insert into outbox_events
                    (id, aggregate_type, aggregate_id, event_type, payload, created_at, published_at)
                values (?, 'Transfer', ?, 'TransferPosted', '{}',
                        statement_timestamp() - (? * interval '1 second'),
                        case when ? then statement_timestamp() else null end)
                """, UUID.randomUUID(), UUID.randomUUID(), ageSeconds, published);
    }
}
