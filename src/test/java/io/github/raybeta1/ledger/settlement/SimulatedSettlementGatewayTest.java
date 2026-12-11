package io.github.raybeta1.ledger.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.raybeta1.ledger.transfer.TransferKind;
import io.github.raybeta1.ledger.transfer.TransferPostedEvent;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SimulatedSettlementGatewayTest {
    @ParameterizedTest
    @ValueSource(doubles = {-0.1, 1.1, Double.NaN, Double.POSITIVE_INFINITY})
    void rejectsInvalidFailureProbabilities(double rate) {
        assertThatThrownBy(() -> new SimulatedSettlementGateway(rate))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("simulated-failure-rate");
    }

    @Test
    void zeroAlwaysSucceedsWithAStableReferenceAndOneAlwaysFails() {
        var event = new TransferPostedEvent(UUID.randomUUID(), UUID.randomUUID(), TransferKind.TRANSFER,
                UUID.randomUUID(), UUID.randomUUID(), 100, "USD", Instant.now());
        var gateway = new SimulatedSettlementGateway(0);
        String reference = gateway.settle(event);
        assertThat(reference).startsWith("stl_");
        assertThat(gateway.settle(event)).isEqualTo(reference);
        assertThatThrownBy(() -> new SimulatedSettlementGateway(1).settle(event))
                .isInstanceOf(TransientSettlementException.class);
    }
}
