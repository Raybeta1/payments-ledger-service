package io.github.raybeta1.ledger.transfer;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.time.Instant;
import java.util.UUID;

public final class TransferDtos {
    private TransferDtos() {}

    /** Amount is in minor units (e.g. cents). */
    public record TransferRequest(@NotNull UUID fromAccountId, @NotNull UUID toAccountId,
                                  @Positive long amount, @NotNull @Pattern(regexp = "[A-Z]{3}") String currency) {}

    public record TransferResponse(UUID id, TransferKind kind, UUID fromAccountId, UUID toAccountId, long amount,
                                   String currency, TransferStatus status, Instant createdAt) {
        public static TransferResponse from(Transfer t) {
            return new TransferResponse(t.getId(), t.getKind(), t.getFromAccountId(), t.getToAccountId(),
                    t.getAmount(), t.getCurrency(), t.getStatus(), t.getCreatedAt());
        }
    }
}
