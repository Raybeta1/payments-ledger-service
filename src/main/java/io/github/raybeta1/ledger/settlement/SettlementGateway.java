package io.github.raybeta1.ledger.settlement;

import io.github.raybeta1.ledger.transfer.TransferPostedEvent;

/**
 * The external system that actually moves money (a bank or card network).
 * Implementations must be idempotent per transfer ID, because a settlement
 * can be attempted more than once.
 */
public interface SettlementGateway {

    /**
     * @return the gateway's reference for the settlement
     * @throws TransientSettlementException for failures worth retrying
     * @throws PermanentSettlementException for failures that will never succeed
     */
    String settle(TransferPostedEvent event);
}
