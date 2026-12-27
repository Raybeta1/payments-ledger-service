package io.github.raybeta1.ledger.account;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

public final class AccountDtos {
    private AccountDtos() {}

    /** @param owner optional; only admins may open accounts for someone else */
    public record CreateAccountRequest(@Pattern(regexp = "[A-Z]{3}") String currency,
                                       @Size(max = 100) @Pattern(regexp = "[^\\x00]*") String owner) {}

    public record DepositRequest(@Positive long amount) {}

    public record AccountResponse(UUID id, String owner, String currency, AccountType type, long balance,
                                  Instant createdAt) {
        public static AccountResponse from(Account a) {
            return new AccountResponse(a.getId(), a.getOwner(), a.getCurrency(), a.getType(), a.getBalance(),
                    a.getCreatedAt());
        }
    }

    public record EntryResponse(long id, UUID transferId, LedgerEntry.Direction direction, long amount,
                                Instant createdAt) {
        public static EntryResponse from(LedgerEntry e) {
            return new EntryResponse(e.getId(), e.getTransferId(), e.getDirection(), e.getAmount(), e.getCreatedAt());
        }
    }
}
