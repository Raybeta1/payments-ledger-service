package io.github.raybeta1.ledger.idempotency;

/** Durable replay state could not be read or completed safely. */
public class StoredIdempotencyException extends IllegalStateException {
    public StoredIdempotencyException(String message) {
        super(message);
    }
}
