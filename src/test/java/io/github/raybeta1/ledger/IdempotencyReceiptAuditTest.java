package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.idempotency.IdempotencyReceiptAudit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpMethod;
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

    @Test
    void incompleteDigestMismatchAndMalformedReceiptsAreDisjointAndRemainUnmodified() {
        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var before = audit.verify();
            String principal = uniqueUser("audit-fixtures");
            jdbc.update("""
                    insert into idempotency_keys (principal, idem_key, request_hash, status_code, response_body, response_digest)
                    values (?, 'incomplete', ?, null, null, null),
                           (?, 'mismatch', ?, 201, '{}', ?),
                           (?, 'malformed', ?, 201, '{', null)
                    """, principal, "a".repeat(64), principal, "b".repeat(64), "0".repeat(64),
                    principal, "c".repeat(64));

            var after = audit.verify();
            assertThat(after.total()).isEqualTo(before.total() + 3);
            assertThat(after.incomplete()).isEqualTo(before.incomplete() + 1);
            assertThat(after.digestMismatches()).isEqualTo(before.digestMismatches() + 1);
            assertThat(after.invalidReceipts()).isEqualTo(before.invalidReceipts() + 1);
            assertThat(after.legacyReadable()).isEqualTo(before.legacyReadable());
            assertThat(after.verifiedDigests()).isEqualTo(before.verifiedDigests());
            assertThat(after.storageConsistent()).isFalse();
            assertThat(after.total()).isEqualTo(after.incomplete() + after.digestMismatches()
                    + after.invalidReceipts() + after.legacyReadable() + after.verifiedDigests());
            assertThat(audit.verify()).isEqualTo(after);
            assertThat(jdbc.queryForObject(
                    "select response_body from idempotency_keys where principal = ? and idem_key = 'malformed'",
                    String.class, principal)).isEqualTo("{");
        });
    }

    @Test
    void receiptAuditIsAdministratorOnlyAndReturnsNoKeysHashesOrBodies() {
        String path = "/api/admin/ledger/idempotency";
        assertThat(call(HttpMethod.GET, path, null, null, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(call(HttpMethod.GET, path, token(uniqueUser("receipt-reader")), null, null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        var response = call(HttpMethod.GET, path, adminToken(), null, null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().keySet()).containsExactlyInAnyOrder("total", "incomplete", "digestMismatches",
                "invalidReceipts", "legacyReadable", "verifiedDigests", "storageConsistent");
        assertThat(response.getBody().get("total")).isInstanceOf(Number.class);
        assertThat(response.getBody().get("storageConsistent")).isInstanceOf(Boolean.class);
    }

    private TransactionTemplate snapshot() {
        var tx = new TransactionTemplate(transactions);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        return tx;
    }
}
