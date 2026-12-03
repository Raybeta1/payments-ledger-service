package io.github.raybeta1.ledger.settlement;

public class TransientSettlementException extends RuntimeException {
    public TransientSettlementException(String message) {
        super(message);
    }
}
