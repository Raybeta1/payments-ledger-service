package io.github.raybeta1.ledger.settlement;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "settlements")
public class Settlement {

    @Id
    private UUID id;

    @Column(name = "transfer_id", nullable = false, unique = true)
    private UUID transferId;

    @Column(name = "external_ref", nullable = false)
    private String externalRef;

    @Column(name = "settled_at", nullable = false)
    private Instant settledAt;

    protected Settlement() {}

    public Settlement(UUID id, UUID transferId, String externalRef, Instant settledAt) {
        this.id = id;
        this.transferId = transferId;
        this.externalRef = externalRef;
        this.settledAt = settledAt;
    }

    public UUID getId() { return id; }
    public UUID getTransferId() { return transferId; }
    public String getExternalRef() { return externalRef; }
    public Instant getSettledAt() { return settledAt; }
}
