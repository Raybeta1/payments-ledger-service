package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.web.SettlementAuditController;
import io.github.raybeta1.ledger.settlement.SettlementService;
import io.github.raybeta1.ledger.settlement.PermanentSettlementException;
import io.github.raybeta1.ledger.transfer.TransferKind;
import io.github.raybeta1.ledger.transfer.TransferPostedEvent;
import java.time.Instant;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class SettlementAuditTest extends IntegrationTest {
    @Autowired SettlementAuditController audit;
    @Autowired PlatformTransactionManager transactions;
    @Autowired SettlementService settlement;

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

    @Test
    void detectsMissingUnexpectedAndMismatchingSettlementRecordsWithoutChangingThem() {
        String owner = token(uniqueUser("settlement-records"));
        UUID from = openAccount(owner), to = openAccount(owner);

        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var before = audit.verify();
            UUID missing = insert(from, to, "SETTLED", 120);
            jdbc.update("update transfers set settled_at = statement_timestamp() where id = ?", missing);

            UUID unexpected = insert(from, to, "SETTLEMENT_FAILED", 120);
            addSettlement(unexpected, 10);
            UUID wrongTimestamp = insert(from, to, "SETTLED", 120);
            jdbc.update("update transfers set settled_at = statement_timestamp() where id = ?", wrongTimestamp);
            addSettlement(wrongTimestamp, 10);

            UUID pendingWithTimestamp = insert(from, to, "POSTED", 120);
            jdbc.update("update transfers set settled_at = statement_timestamp() where id = ?", pendingWithTimestamp);

            var report = audit.verify();
            assertThat(report.missingRecords()).isEqualTo(before.missingRecords() + 1);
            assertThat(report.unexpectedRecords()).isEqualTo(before.unexpectedRecords() + 1);
            assertThat(report.timestampMismatches()).isEqualTo(before.timestampMismatches() + 2);
            assertThat(report.recordsConsistent()).isFalse();
            assertThat(audit.verify().missingRecords()).isEqualTo(report.missingRecords());
        });
    }

    @Test
    void healthyPendingAndTerminalRecordsDoNotRaiseFalseDiscrepancies() {
        String owner = token(uniqueUser("settlement-healthy"));
        UUID from = openAccount(owner), to = openAccount(owner);

        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var before = audit.verify();
            assertThat(before.recordsConsistent()).isTrue();
            insert(from, to, "POSTED", 120);
            insert(from, to, "SETTLEMENT_FAILED", 120);
            UUID settled = insert(from, to, "SETTLED", 120);
            jdbc.update("update transfers set settled_at = statement_timestamp() where id = ?", settled);
            jdbc.update("""
                    insert into settlements (id, transfer_id, external_ref, settled_at)
                    select ?, id, 'fixture-matching', settled_at from transfers where id = ?
                    """, UUID.randomUUID(), settled);

            var healthy = audit.verify();
            assertThat(healthy.recordsConsistent()).isTrue();
            assertThat(healthy.posted()).isEqualTo(before.posted() + 1);
            assertThat(healthy.settlementFailed()).isEqualTo(before.settlementFailed() + 1);
            assertThat(healthy.settled()).isEqualTo(before.settled() + 1);
            insert(from, to, "UNKNOWN", 120);
            var unknown = audit.verify();
            assertThat(unknown.unknownStatus()).isEqualTo(healthy.unknownStatus() + 1);
            assertThat(unknown.missingRecords()).isZero();
            assertThat(unknown.unexpectedRecords()).isZero();
            assertThat(unknown.timestampMismatches()).isZero();
            assertThat(unknown.recordsConsistent()).isFalse();
        });
    }

    @Test
    void aPendingTransferWithMultipleProcessedEnvelopesCountsOnlyOnce() {
        String owner = token(uniqueUser("marker-audit"));
        UUID from = openAccount(owner), to = openAccount(owner);
        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            var before = audit.verify();
            UUID pending = insert(from, to, "POSTED", 120);
            UUID unrelatedConsumer = insert(from, to, "POSTED", 120);
            for (int i = 0; i < 2; i++) {
                insertEnvelopeMarker(pending, "settlement");
            }
            insertEnvelopeMarker(unrelatedConsumer, "other-consumer");

            var report = audit.verify();
            assertThat(report.pendingWithProcessedMarkers()).isEqualTo(before.pendingWithProcessedMarkers() + 1);
            assertThat(report.recordsConsistent()).isFalse();
            assertThat(report.pendingWithProcessedMarkers()).isEqualTo(audit.verify().pendingWithProcessedMarkers());
        });
    }

    private void insertEnvelopeMarker(UUID transfer, String consumer) {
        UUID event = UUID.randomUUID();
        jdbc.update("""
                insert into outbox_events (id, aggregate_type, aggregate_id, event_type, payload)
                values (?, 'Transfer', ?, 'TransferPosted', '{}')
                """, event, transfer);
        jdbc.update("insert into processed_events (consumer, event_id) values (?, ?)", consumer, event);
    }

    @Test
    void realPendingMarkerBlocksAlternateSettlementAndLeavesExistingRecordsIntact() {
        String owner = token(uniqueUser("marker-recovery"));
        UUID from = openAccount(owner), to = openAccount(owner);
        snapshot().executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            UUID pending = insert(from, to, "POSTED", 120);
            insertEnvelopeMarker(pending, "settlement");
            var event = new TransferPostedEvent(UUID.randomUUID(), pending, TransferKind.TRANSFER,
                    from, to, 1, "USD", Instant.now());
            assertThatThrownBy(() -> settlement.settle(event))
                    .isInstanceOf(PermanentSettlementException.class).hasMessageContaining("another processed envelope");
            assertThat(status(pending)).isEqualTo("POSTED");
            assertThat(jdbc.queryForObject("select count(*) from settlements where transfer_id = ?", Long.class, pending))
                    .isZero();
            // The failed attempt's newly inserted marker is rolled back with this fixture.
            assertThat(audit.verify().pendingWithProcessedMarkers()).isPositive();
        });
    }

    @Test
    void settlementSummaryReturnsOnlyAggregateDiagnosticsToAdministrators() {
        String path = "/api/admin/ledger/settlements";
        assertThat(call(HttpMethod.GET, path, null, null, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(call(HttpMethod.GET, path, token(uniqueUser("audit-reader")), null, null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        var response = call(HttpMethod.GET, path, adminToken(), null, null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("recordsConsistent")).isEqualTo(true);
        assertThat(response.getBody().get("posted")).isInstanceOf(Number.class);
        assertThat(response.getBody().get("settled")).isInstanceOf(Number.class);
        assertThat(response.getBody().get("settlementFailed")).isInstanceOf(Number.class);
        assertThat(response.getBody().get("pendingWithProcessedMarkers")).isEqualTo(0);
        assertThat(response.getBody().size()).isEqualTo(10);
    }

    private void addSettlement(UUID transfer, int ageSeconds) {
        jdbc.update("""
                insert into settlements (id, transfer_id, external_ref, settled_at)
                values (?, ?, 'fixture', statement_timestamp() - (? * interval '1 second'))
                """, UUID.randomUUID(), transfer, ageSeconds);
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
