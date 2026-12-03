package io.github.raybeta1.ledger.transfer;

import java.time.Instant;
import java.util.UUID;

/** Published (via the outbox) after a transfer is committed to the ledger. */
public record TransferPostedEvent(
        UUID eventId,
        UUID transferId,
        TransferKind kind,
        UUID fromAccountId,
        UUID toAccountId,
        long amount,
        String currency,
        Instant occurredAt) {

    public static final String TYPE = "TransferPosted";
}
