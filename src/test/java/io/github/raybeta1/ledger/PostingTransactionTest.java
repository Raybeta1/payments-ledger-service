package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.security.Caller;
import io.github.raybeta1.ledger.transfer.TransferAppService;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferRequest;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class PostingTransactionTest extends IntegrationTest {
    @Autowired TransferAppService transfers;
    @Autowired PlatformTransactionManager transactions;
    @Autowired MeterRegistry meters;

    @Test
    void committedPostingHasOneDurableOutboxEnvelopeForItsTransfer() {
        String token = token(uniqueUser("committed-outbox"));
        UUID from = openAccount(token), to = openAccount(token);
        deposit(from, 500);
        var response = transfer(token, UUID.randomUUID().toString(), from, to, 200);
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        UUID id = UUID.fromString((String) response.getBody().get("id"));

        var rows = jdbc.queryForList("""
                select event_type, id::text as row_id, payload::jsonb ->> 'eventId' as event_id,
                    payload::jsonb ->> 'transferId' as transfer_id,
                    payload::jsonb ->> 'amount' as amount
                from outbox_events where aggregate_id = ?
                """, id);
        assertThat(rows).hasSize(1);
        var event = rows.getFirst();
        assertThat(event.get("event_type")).isEqualTo("TransferPosted");
        assertThat(event.get("event_id")).isEqualTo(event.get("row_id"));
        assertThat(event.get("transfer_id")).isEqualTo(id.toString());
        assertThat(event.get("amount")).isEqualTo("200");
    }

    @Test
    void outerRollbackUndoesLedgerWriteReplayKeyAndOutboxWithoutCountingTheTransfer() {
        String owner = uniqueUser("rollback");
        String token = token(owner);
        UUID from = openAccount(token);
        UUID to = openAccount(token);
        deposit(from, 500);
        String key = UUID.randomUUID().toString();
        var caller = new Caller(owner, false);
        var request = new TransferRequest(from, to, 200, "USD");
        var counter = meters.get("ledger.transfers.posted").counter();
        double before = counter.count();

        UUID id = new TransactionTemplate(transactions).execute(tx -> {
            var result = transfers.transfer(caller, key, request);
            assertThat(result.replayed()).isFalse();
            assertThat(counter.count()).isEqualTo(before);
            tx.setRollbackOnly();
            return result.body().id();
        });

        assertThat(counter.count()).isEqualTo(before);
        assertThat(balance(from)).isEqualTo(500);
        assertThat(balance(to)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from transfers where id = ?", Long.class, id)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from ledger_entries where transfer_id = ?", Long.class, id))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from outbox_events where aggregate_id = ?", Long.class, id))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from idempotency_keys where principal = ? and idem_key = ?",
                Long.class, owner, key)).isZero();

        assertThat(transfers.transfer(caller, key, request).replayed()).isFalse();
        assertThat(counter.count()).isEqualTo(before + 1);
        assertThat(balance(from)).isEqualTo(300);
        assertThat(balance(to)).isEqualTo(200);
    }
}
