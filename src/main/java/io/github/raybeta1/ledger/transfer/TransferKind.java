package io.github.raybeta1.ledger.transfer;

public enum TransferKind {
    /** Between two customer accounts. */
    TRANSFER,
    /** From a system funding account into a customer account. */
    DEPOSIT
}
