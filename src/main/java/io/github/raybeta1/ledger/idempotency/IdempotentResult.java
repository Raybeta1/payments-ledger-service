package io.github.raybeta1.ledger.idempotency;

/**
 * @param replayed true if the body is the stored response of an earlier request with the same key
 */
public record IdempotentResult<T>(int status, T body, boolean replayed) {}
