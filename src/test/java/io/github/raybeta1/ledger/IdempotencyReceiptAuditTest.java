package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.idempotency.IdempotencyReceiptAudit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class IdempotencyReceiptAuditTest extends IntegrationTest {
    @Autowired IdempotencyReceiptAudit audit;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void realPostingIncreasesVerifiedCountAndLegacyInspectionDoesNotWriteAHash() {
        String user = uniqueUser("receipt-audit");
        String token = token(user);
        UUID from = openAccount(token), to = openAccount(token);
        deposit(from, 100);
        var baseline = audit.verify();
        String key = UUID.randomUUID().toString();
        assertThat(transfer(token, key, from, to, 20).getStatusCode().value()).isEqualTo(201);
        var after = audit.verify();
        assertThat(after.total()).isEqualTo(baseline.total() + 1);
        assertThat(after.verifiedDigests()).isEqualTo(baseline.verifiedDigests() + 1);
        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            jdbc.update("update idempotency_keys set response_digest = null where principal = ? and idem_key = ?",
                    user, key);
            var legacy = audit.verify();
            assertThat(legacy.legacyReadable()).isEqualTo(after.legacyReadable() + 1);
            assertThat(legacy.verifiedDigests()).isEqualTo(after.verifiedDigests() - 1);
            assertThat(jdbc.queryForObject(
                    "select response_digest from idempotency_keys where principal = ? and idem_key = ?",
                    String.class, user, key)).isNull();
            assertThat(balance(from)).isEqualTo(80);
            assertThat(balance(to)).isEqualTo(20);
        });
    }

    private TransactionTemplate snapshot() {
        var tx = new TransactionTemplate(transactions);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return tx;
    }
}
