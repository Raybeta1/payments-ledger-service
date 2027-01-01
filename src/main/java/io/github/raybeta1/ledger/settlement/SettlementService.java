package io.github.raybeta1.ledger.settlement;

import io.github.raybeta1.ledger.transfer.Transfer;
import io.github.raybeta1.ledger.transfer.TransferPostedEvent;
import io.github.raybeta1.ledger.transfer.TransferRepository;
import io.github.raybeta1.ledger.transfer.TransferStatus;
import io.github.raybeta1.ledger.metrics.CommitCounters;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Idempotent settlement. The (consumer, event ID) row in processed_events is
 * inserted in the same transaction as the settlement, so a redelivered event
 * is detected and skipped, and a failed attempt leaves no trace and can be
 * retried.
 */
@Service
public class SettlementService {

    public static final String CONSUMER = "settlement";
    private static final Logger log = LoggerFactory.getLogger(SettlementService.class);

    private final JdbcTemplate jdbc;
    private final TransferRepository transfers;
    private final SettlementRepository settlements;
    private final SettlementGateway gateway;
    private final Counter settled;
    private final Counter duplicates;
    private final Counter failed;

    public SettlementService(JdbcTemplate jdbc, TransferRepository transfers, SettlementRepository settlements,
                             SettlementGateway gateway, MeterRegistry meters) {
        this.jdbc = jdbc;
        this.transfers = transfers;
        this.settlements = settlements;
        this.gateway = gateway;
        this.settled = Counter.builder("ledger.settlement.settled").register(meters);
        this.duplicates = Counter.builder("ledger.settlement.duplicates").register(meters);
        this.failed = Counter.builder("ledger.settlement.failed").register(meters);
    }

    /** @return true if settled now, false if this event or transfer is already terminal */
    @Transactional
    public boolean settle(TransferPostedEvent event) {
        int fresh = jdbc.update(
                "insert into processed_events (consumer, event_id) values (?, ?) on conflict do nothing",
                CONSUMER, event.eventId());
        Transfer t = transfers.findByIdForUpdate(event.transferId())
                .orElseThrow(() -> new PermanentSettlementException("unknown transfer " + event.transferId()));
        requireMatchingPosting(t, event);
        if (fresh == 0 && t.getStatus() == TransferStatus.POSTED) {
            // A committed deduplication marker cannot coexist with a pending
            // transfer in the healthy atomic write path. Do not call the rail.
            throw new PermanentSettlementException("pending transfer has an existing processed marker " + t.getId());
        }
        if (t.getStatus() != TransferStatus.POSTED) {
            // A different event ID can still refer to a transfer that is already terminal.
            duplicates.increment();
            return false;
        }
        requireNoExistingSettlement(t);
        requireNoOtherProcessedEnvelope(t, event.eventId());
        String ref = gateway.settle(event);
        if (ref == null || ref.isBlank() || ref.length() > 64 || ref.indexOf(0) >= 0) {
            // Do not turn an unusable external result into a successful local settlement.
            throw new TransientSettlementException("gateway returned an unusable settlement reference");
        }
        Instant now = Instant.now();
        t.markSettled(now);
        settlements.save(new Settlement(UUID.randomUUID(), t.getId(), ref, now));
        CommitCounters.incrementAfterCommit(settled);
        return true;
    }

    /**
     * A valid envelope must describe the actual persisted posting. The event
     * timestamp is not compared: database timestamp precision can differ.
     */
    private static void requireMatchingPosting(Transfer t, TransferPostedEvent e) {
        if (t.getKind() != e.kind() || t.getAmount() != e.amount()
                || !t.getFromAccountId().equals(e.fromAccountId())
                || !t.getToAccountId().equals(e.toAccountId())
                || !t.getCurrency().equals(e.currency())) {
            throw new PermanentSettlementException("event does not match persisted transfer " + t.getId());
        }
    }

    private void requireNoExistingSettlement(Transfer t) {
        if (settlements.findByTransferId(t.getId()).isPresent()) {
            // A POSTED transfer with a settlement row is inconsistent, not a
            // healthy duplicate. Do not call the gateway or mark it failed.
            throw new PermanentSettlementException("pending transfer has an existing settlement " + t.getId());
        }
    }

    private void requireNoOtherProcessedEnvelope(Transfer t, UUID eventId) {
        Boolean processed = jdbc.queryForObject("""
                select exists (
                    select 1 from outbox_events e
                    join processed_events p on p.event_id = e.id and p.consumer = ?
                    where e.aggregate_type = 'Transfer' and e.event_type = 'TransferPosted'
                      and e.aggregate_id = ? and e.id <> ?
                )
                """, Boolean.class, CONSUMER, t.getId(), eventId);
        if (Boolean.TRUE.equals(processed)) {
            throw new PermanentSettlementException("pending transfer has another processed envelope " + t.getId());
        }
    }

    /** Called for events that landed in the dead-letter topic. */
    @Transactional
    public void markFailed(TransferPostedEvent event) {
        Transfer t = transfers.findByIdForUpdate(event.transferId())
                .orElseThrow(() -> new PermanentSettlementException("unknown transfer " + event.transferId()));
        requireMatchingPosting(t, event);
        if (t.getStatus() == TransferStatus.POSTED) {
            requireNoExistingSettlement(t);
            // A marker created by an earlier successful attempt is a durable
            // inconsistency here, not permission for the DLT to declare failure.
            Boolean processed = jdbc.queryForObject(
                    "select exists (select 1 from processed_events where consumer = ? and event_id = ?)",
                    Boolean.class, CONSUMER, event.eventId());
            if (Boolean.TRUE.equals(processed)) {
                throw new PermanentSettlementException("pending transfer has an existing processed marker " + t.getId());
            }
            requireNoOtherProcessedEnvelope(t, event.eventId());
        }
        if (t.markSettlementFailed()) {
            CommitCounters.incrementAfterCommit(failed);
            log.warn("transfer {} marked SETTLEMENT_FAILED", event.transferId());
        }
    }
}
