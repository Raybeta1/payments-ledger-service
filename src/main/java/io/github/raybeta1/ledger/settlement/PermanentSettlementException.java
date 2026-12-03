package io.github.raybeta1.ledger.settlement;

/** Not retried: the record goes straight to the dead-letter topic. */
public class PermanentSettlementException extends RuntimeException {
    public PermanentSettlementException(String message) {
        super(message);
    }

    public PermanentSettlementException(String message, Throwable cause) {
        super(message, cause);
    }
}
