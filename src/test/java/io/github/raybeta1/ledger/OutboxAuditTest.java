package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.web.OutboxAuditController;
import io.github.raybeta1.ledger.transfer.TransferPostedEvent;
import io.github.raybeta1.ledger.transfer.TransferKind;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxAuditTest extends IntegrationTest {
    @Autowired OutboxAuditController audit;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ObjectMapper mapper;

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

    @Test
    void detectsMissingDuplicateAndOrphanEnvelopesWithoutRepairingData() {
        String owner = token(uniqueUser("outbox-reconcile"));
        UUID from = openAccount(owner), to = openAccount(owner);
        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var before = audit.verify();
            UUID missing = transferFixture(from, to, "TRANSFER");
            insert(missing, "Transfer", "Other", 30, false);
            UUID duplicate = transferFixture(from, to, "DEPOSIT");
            insert(duplicate, "Transfer", "TransferPosted", 30, false);
            insert(duplicate, "Transfer", "TransferPosted", 30, true);
            insert(UUID.randomUUID(), "Transfer", "TransferPosted", 30, false);
            var report = audit.verify();
            assertThat(report.missingTransfers()).isEqualTo(before.missingTransfers() + 1);
            assertThat(report.duplicateTransfers()).isEqualTo(before.duplicateTransfers() + 1);
            assertThat(report.orphanEvents()).isEqualTo(before.orphanEvents() + 1);
            assertThat(report.recordsConsistent()).isFalse();
            assertThat(audit.verify().missingTransfers()).isEqualTo(report.missingTransfers());
            assertThat(audit.verify().duplicateTransfers()).isEqualTo(report.duplicateTransfers());
            assertThat(audit.verify().orphanEvents()).isEqualTo(report.orphanEvents());
        });
    }

    @Test
    void aPendingEnvelopeAndPublishedDepositAreBothConsistent() {
        String owner = token(uniqueUser("outbox-healthy"));
        UUID from = openAccount(owner), to = openAccount(owner);
        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var before = audit.verify();
            assertThat(before.recordsConsistent()).isTrue();
            insertMatching(transferFixture(from, to, "TRANSFER"), from, to, TransferKind.TRANSFER, false);
            insertMatching(transferFixture(from, to, "DEPOSIT"), from, to, TransferKind.DEPOSIT, true);
            var report = audit.verify();
            assertThat(report.recordsConsistent()).isTrue();
            assertThat(report.pending()).isEqualTo(before.pending() + 1);
            assertThat(report.published()).isEqualTo(before.published() + 1);
        });
    }

    @Test
    void malformedOrIncompletePayloadIsReportedWithoutBreakingTheAudit() {
        String owner = token(uniqueUser("outbox-malformed"));
        UUID from = openAccount(owner), to = openAccount(owner);
        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var before = audit.verify();
            UUID transfer = transferFixture(from, to, "TRANSFER");
            insertMatching(transfer, from, to, TransferKind.TRANSFER, false);
            for (String malformed : java.util.List.of("{", "null", "{}", "[]")) {
                jdbc.update("update outbox_events set payload = ? where aggregate_id = ?", malformed, transfer);
                var report = audit.verify();
                assertThat(report.payloadMismatches()).isEqualTo(before.payloadMismatches() + 1);
                assertThat(report.recordsConsistent()).isFalse();
                assertThat(report.missingTransfers()).isEqualTo(before.missingTransfers());
                assertThat(jdbc.queryForObject("select payload from outbox_events where aggregate_id = ?",
                        String.class, transfer)).isEqualTo(malformed);
            }
        });
    }

    @Test
    void aDuplicateEnvelopeWithInvalidPayloadCountsAsOneBadRowNotOneBadTransferPerField() {
        String owner = token(uniqueUser("outbox-bad-duplicate"));
        UUID from = openAccount(owner), to = openAccount(owner);
        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var before = audit.verify();
            UUID transfer = transferFixture(from, to, "TRANSFER");
            insertMatching(transfer, from, to, TransferKind.TRANSFER, false);
            insert(transfer, "Transfer", "TransferPosted", 30, true);
            insert(transfer, "Transfer", "TransferPosted", 30, true);
            insert(UUID.randomUUID(), "Transfer", "TransferPosted", 30, true);
            var report = audit.verify();
            assertThat(report.duplicateTransfers()).isEqualTo(before.duplicateTransfers() + 1);
            assertThat(report.payloadMismatches()).isEqualTo(before.payloadMismatches() + 2);
            assertThat(report.orphanEvents()).isEqualTo(before.orphanEvents() + 1);
            assertThat(report.recordsConsistent()).isFalse();
        });
    }

    @Test
    void detectsWellFormedPayloadWithWrongIdentityOrPostingDetails() {
        String owner = token(uniqueUser("outbox-mismatch"));
        UUID from = openAccount(owner), to = openAccount(owner);
        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var before = audit.verify();
            UUID transfer = transferFixture(from, to, "TRANSFER");
            insertMatching(transfer, from, to, TransferKind.TRANSFER, true);
            String original = jdbc.queryForObject("select payload from outbox_events where aggregate_id = ?",
                    String.class, transfer);
            UUID eventId = jdbc.queryForObject("select id from outbox_events where aggregate_id = ?",
                    UUID.class, transfer);
            var substitutions = java.util.Map.of(
                    "eventId", UUID.randomUUID().toString(),
                    "transferId", UUID.randomUUID().toString(),
                    "fromAccountId", to.toString(),
                    "toAccountId", from.toString(),
                    "kind", "DEPOSIT",
                    "currency", "EUR");
            substitutions.forEach((field, value) -> {
                jdbc.update("""
                        update outbox_events set payload =
                            jsonb_set(cast(? as jsonb), array[?]::text[], to_jsonb(cast(? as text)))::text
                        where id = ?
                        """, original, field, value, eventId);
                assertThat(audit.verify().payloadMismatches()).isEqualTo(before.payloadMismatches() + 1);
            });
            jdbc.update("""
                    update outbox_events set payload = jsonb_set(cast(? as jsonb), '{amount}', '2')::text
                    where id = ?
                    """, original, eventId);
            assertThat(audit.verify().payloadMismatches()).isEqualTo(before.payloadMismatches() + 1);
            jdbc.update("update outbox_events set payload = ? where id = ?", original, eventId);
            assertThat(audit.verify().recordsConsistent()).isTrue();
        });
    }

    @Test
    void aggregateOutboxReportIsAdministratorOnlyAndDoesNotExposePayloads() {
        String path = "/api/admin/ledger/outbox";
        assertThat(call(HttpMethod.GET, path, null, null, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(call(HttpMethod.GET, path, token(uniqueUser("outbox-reader")), null, null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        var response = call(HttpMethod.GET, path, adminToken(), null, null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().keySet()).containsExactlyInAnyOrder(
                "pending", "published", "oldestPendingAgeSeconds", "missingTransfers", "duplicateTransfers",
                "orphanEvents", "payloadMismatches", "recordsConsistent");
        assertThat(response.getBody().get("recordsConsistent")).isEqualTo(true);
    }

    @Test
    void committedDepositAndRetriedTransferEachHaveExactlyOneEnvelope() {
        String owner = token(uniqueUser("outbox-replay"));
        UUID from = openAccount(owner), to = openAccount(owner);
        var before = audit.verify();
        deposit(from, 300);
        String key = UUID.randomUUID().toString();
        var first = transfer(owner, key, from, to, 100);
        var retry = transfer(owner, key, from, to, 100);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(retry.getBody().get("id")).isEqualTo(first.getBody().get("id"));
        var after = audit.verify();
        assertThat(after.pending() + after.published()).isEqualTo(before.pending() + before.published() + 2);
        assertThat(after.recordsConsistent()).isTrue();
    }

    @Test
    void timestampAuditAllowsStorageRoundingButDetectsWrongPostingTime() {
        String owner = token(uniqueUser("outbox-time"));
        UUID from = openAccount(owner), to = openAccount(owner);
        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var before = audit.verify();
            UUID transfer = transferFixture(from, to, "TRANSFER");
            insertMatching(transfer, from, to, TransferKind.TRANSFER, true);
            var created = jdbc.queryForObject("select created_at from transfers where id = ?",
                    java.time.OffsetDateTime.class, transfer).toInstant();
            String original = jdbc.queryForObject("select payload from outbox_events where aggregate_id = ?",
                    String.class, transfer);
            for (long nanos : new long[] {-999, 999, -1_000, 1_000, 1_000_000_000}) {
                jdbc.update("""
                        update outbox_events set payload =
                            jsonb_set(cast(? as jsonb), '{occurredAt}', to_jsonb(cast(? as text)))::text
                        where aggregate_id = ?
                        """, original, created.plusNanos(nanos).toString(), transfer);
                assertThat(audit.verify().payloadMismatches())
                        .isEqualTo(before.payloadMismatches() + (Math.abs(nanos) >= 1_000 ? 1 : 0));
            }
        });
    }

    private void insertMatching(UUID transfer, UUID from, UUID to, TransferKind kind, boolean published) {
        UUID eventId = UUID.randomUUID();
        var created = jdbc.queryForObject("select created_at from transfers where id = ?",
                java.time.OffsetDateTime.class, transfer).toInstant();
        var event = new TransferPostedEvent(eventId, transfer, kind, from, to, 1, "USD", created);
        String payload;
        try {
            payload = mapper.writeValueAsString(event);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new AssertionError(e);
        }
        jdbc.update("""
                insert into outbox_events
                    (id, aggregate_type, aggregate_id, event_type, payload, created_at, published_at)
                values (?, 'Transfer', ?, 'TransferPosted', ?, statement_timestamp(),
                        case when ? then statement_timestamp() else null end)
                """, eventId, transfer, payload, published);
    }

    private UUID transferFixture(UUID from, UUID to, String kind) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                insert into transfers
                    (id, kind, from_account_id, to_account_id, amount, currency, status, created_at)
                values (?, ?, ?, ?, 1, 'USD', 'POSTED', statement_timestamp())
                """, id, kind, from, to);
        return id;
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
