package io.github.raybeta1.ledger.settlement;

import io.github.raybeta1.ledger.transfer.TransferPostedEvent;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Stand-in for a real payment rail. Its reference is derived from the
 * transfer ID, so repeating a settlement is harmless. A configurable share of
 * calls fails transiently to exercise the retry path.
 */
@Component
public class SimulatedSettlementGateway implements SettlementGateway {

    private final double transientFailureRate;

    public SimulatedSettlementGateway(@Value("${ledger.settlement.simulated-failure-rate:0.0}") double rate) {
        if (!Double.isFinite(rate) || rate < 0 || rate > 1) {
            throw new IllegalArgumentException("ledger.settlement.simulated-failure-rate must be between 0 and 1");
        }
        this.transientFailureRate = rate;
    }

    @Override
    public String settle(TransferPostedEvent event) {
        if (transientFailureRate > 0 && ThreadLocalRandom.current().nextDouble() < transientFailureRate) {
            throw new TransientSettlementException("simulated gateway timeout");
        }
        return "stl_" + event.transferId().toString().replace("-", "").substring(0, 20);
    }
}
