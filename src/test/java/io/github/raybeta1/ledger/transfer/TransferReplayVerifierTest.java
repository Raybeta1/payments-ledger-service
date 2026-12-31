package io.github.raybeta1.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.raybeta1.ledger.account.AccountRepository;
import io.github.raybeta1.ledger.account.LedgerEntryRepository;
import io.github.raybeta1.ledger.idempotency.StoredIdempotencyException;
import io.github.raybeta1.ledger.outbox.OutboxWriter;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferResponse;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TransferReplayVerifierTest {
    @Test
    void verifiesReceiptTimestampWithinDatabasePrecisionButRejectsAChangedTime() {
        EntityManager em = mock(EntityManager.class);
        var meters = new SimpleMeterRegistry();
        try {
            var service = new TransferService(mock(AccountRepository.class), mock(LedgerEntryRepository.class),
                    em, mock(OutboxWriter.class), meters);
            UUID id = UUID.randomUUID(), from = UUID.randomUUID(), to = UUID.randomUUID();
            Instant persistedTime = Instant.parse("2026-01-01T00:00:01.123456Z");
            Transfer persisted = new Transfer(id, TransferKind.TRANSFER, from, to, 50, "USD", persistedTime);
            when(em.find(Transfer.class, id)).thenReturn(persisted);
            for (long nanos : new long[] {-500, 0, 499}) {
                var receipt = new TransferResponse(id, TransferKind.TRANSFER, from, to, 50, "USD",
                        TransferStatus.POSTED, persistedTime.plusNanos(nanos));
                service.verifyReplay(receipt, TransferKind.TRANSFER, from, to, 50, "USD");
            }
            var shifted = new TransferResponse(id, TransferKind.TRANSFER, from, to, 50, "USD",
                    TransferStatus.POSTED, persistedTime.plusSeconds(1));
            assertThatThrownBy(() -> service.verifyReplay(shifted, TransferKind.TRANSFER, from, to, 50, "USD"))
                    .isInstanceOf(StoredIdempotencyException.class);
        } finally {
            meters.close();
        }
    }
}
