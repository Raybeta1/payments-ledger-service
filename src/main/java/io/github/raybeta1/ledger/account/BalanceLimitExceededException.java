package io.github.raybeta1.ledger.account;

/** The posting would put a balance outside the database's signed BIGINT range. */
public class BalanceLimitExceededException extends RuntimeException {
    public BalanceLimitExceededException() {
        super("posting would exceed the account balance range");
    }
}
