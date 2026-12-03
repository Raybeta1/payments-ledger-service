package io.github.raybeta1.ledger.account;

public enum AccountType {
    /** A customer account; its balance can never go below zero. */
    USER,
    /** A funding account representing money outside the ledger; may go negative. */
    SYSTEM
}
