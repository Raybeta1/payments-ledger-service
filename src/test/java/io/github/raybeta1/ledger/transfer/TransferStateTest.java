package io.github.raybeta1.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TransferStateTest {
    private final Transfer transfer = new Transfer(UUID.randomUUID(), TransferKind.TRANSFER, UUID.randomUUID(),
            UUID.randomUUID(), 250, "USD", Instant.EPOCH);

    @Test
    void settlementTimestampIsNotRewrittenByADuplicateOrLaterFailure() {
        var firstSettlement = Instant.EPOCH.plusSeconds(1);
        assertThat(transfer.markSettled(firstSettlement)).isTrue();
        assertThat(transfer.markSettled(firstSettlement.plusSeconds(1))).isFalse();
        assertThat(transfer.markSettlementFailed()).isFalse();
        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.SETTLED);
        assertThat(transfer.getSettledAt()).isEqualTo(firstSettlement);
    }

    @Test
    void failedSettlementCannotTransitionAgainThroughTheSameStateMachine() {
        assertThat(transfer.markSettlementFailed()).isTrue();
        assertThat(transfer.markSettlementFailed()).isFalse();
        assertThat(transfer.markSettled(Instant.EPOCH.plusSeconds(1))).isFalse();
        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.SETTLEMENT_FAILED);
        assertThat(transfer.getSettledAt()).isNull();
    }
}
