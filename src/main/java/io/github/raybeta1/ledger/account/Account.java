package io.github.raybeta1.ledger.account;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "accounts")
public class Account {

    public static final String FUNDING_OWNER = "SYSTEM:FUNDING";

    @Id
    private UUID id;

    @Column(nullable = false)
    private String owner;

    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AccountType type;

    /** Balance in minor units (e.g. cents). */
    @Column(nullable = false)
    private long balance;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Account() {}

    public Account(UUID id, String owner, String currency, AccountType type) {
        this.id = id;
        this.owner = owner;
        this.currency = currency;
        this.type = type;
        this.createdAt = Instant.now();
    }

    public void debit(long amount) {
        requirePositive(amount);
        if (type == AccountType.USER && balance < amount) {
            throw new InsufficientFundsException(id, balance, amount);
        }
        try {
            balance = Math.subtractExact(balance, amount);
        } catch (ArithmeticException e) {
            throw new BalanceLimitExceededException();
        }
    }

    public void credit(long amount) {
        requirePositive(amount);
        try {
            balance = Math.addExact(balance, amount);
        } catch (ArithmeticException e) {
            throw new BalanceLimitExceededException();
        }
    }

    private static void requirePositive(long amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("posting amount must be positive");
        }
    }

    public UUID getId() { return id; }
    public String getOwner() { return owner; }
    public String getCurrency() { return currency; }
    public AccountType getType() { return type; }
    public long getBalance() { return balance; }
    public Instant getCreatedAt() { return createdAt; }
}
