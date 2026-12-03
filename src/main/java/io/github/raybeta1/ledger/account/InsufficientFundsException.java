package io.github.raybeta1.ledger.account;

import java.util.UUID;

public class InsufficientFundsException extends RuntimeException {
    public InsufficientFundsException(UUID accountId, long balance, long requested) {
        super("account " + accountId + " has " + balance + ", needs " + requested);
    }
}
