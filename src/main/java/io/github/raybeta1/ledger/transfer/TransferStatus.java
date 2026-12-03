package io.github.raybeta1.ledger.transfer;

public enum TransferStatus {
    /** Balanced entries are on the ledger; settlement is pending. */
    POSTED,
    /** The settlement consumer confirmed the payment with the settlement gateway. */
    SETTLED,
    /** Settlement failed permanently or exhausted its retries (event is in the DLT). */
    SETTLEMENT_FAILED
}
