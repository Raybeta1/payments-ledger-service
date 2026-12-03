package io.github.raybeta1.ledger.transfer;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "transfers")
public class Transfer {

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransferKind kind;

    @Column(name = "from_account_id", nullable = false)
    private UUID fromAccountId;

    @Column(name = "to_account_id", nullable = false)
    private UUID toAccountId;

    @Column(nullable = false)
    private long amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransferStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "settled_at")
    private Instant settledAt;

    protected Transfer() {}

    public Transfer(UUID id, TransferKind kind, UUID fromAccountId, UUID toAccountId, long amount, String currency,
                    Instant createdAt) {
        this.id = id;
        this.kind = kind;
        this.fromAccountId = fromAccountId;
        this.toAccountId = toAccountId;
        this.amount = amount;
        this.currency = currency;
        this.status = TransferStatus.POSTED;
        this.createdAt = createdAt;
    }

    /** @return false if the transfer was not awaiting settlement */
    public boolean markSettled(Instant at) {
        if (status != TransferStatus.POSTED) {
            return false;
        }
        status = TransferStatus.SETTLED;
        settledAt = at;
        return true;
    }

    public boolean markSettlementFailed() {
        if (status != TransferStatus.POSTED) {
            return false;
        }
        status = TransferStatus.SETTLEMENT_FAILED;
        return true;
    }

    public UUID getId() { return id; }
    public TransferKind getKind() { return kind; }
    public UUID getFromAccountId() { return fromAccountId; }
    public UUID getToAccountId() { return toAccountId; }
    public long getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public TransferStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getSettledAt() { return settledAt; }
}
