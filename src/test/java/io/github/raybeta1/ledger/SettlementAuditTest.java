package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.web.SettlementAuditController;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class SettlementAuditTest extends IntegrationTest {
    @Autowired SettlementAuditController audit;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void separatesStoredStatusesAndMeasuresAgeOnlyForPostedTransfers() {
        String owner = token(uniqueUser("settlement-audit"));
        UUID from = openAccount(owner), to = openAccount(owner);

        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var before = audit.verify();
            insert(from, to, "POSTED", 3600);
            insert(from, to, "SETTLED", 86400);
            insert(from, to, "SETTLEMENT_FAILED", 86400);
            insert(from, to, "UNKNOWN", 86400);

            var report = audit.verify();
            assertThat(report.posted()).isEqualTo(before.posted() + 1);
            assertThat(report.settled()).isEqualTo(before.settled() + 1);
            assertThat(report.settlementFailed()).isEqualTo(before.settlementFailed() + 1);
            assertThat(report.unknownStatus()).isEqualTo(before.unknownStatus() + 1);
            assertThat(report.oldestPostedAgeSeconds()).isBetween(3599.0, 3660.0);
        });
    }

    private TransactionTemplate snapshot() {
        var tx = new TransactionTemplate(transactions);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return tx;
    }

    /** Isolated, uncommitted diagnostic fixture; no outbox or financial write path. */
    private UUID insert(UUID from, UUID to, String status, int ageSeconds) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into transfers
                    (id, kind, from_account_id, to_account_id, amount, currency, status, created_at)
                values (?, 'TRANSFER', ?, ?, 1, 'USD', ?,
                        statement_timestamp() - (? * interval '1 second'))
                """, id, from, to, status, ageSeconds);
        return id;
    }
}
