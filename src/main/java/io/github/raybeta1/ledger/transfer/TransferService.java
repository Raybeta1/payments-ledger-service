package io.github.raybeta1.ledger.transfer;

import io.github.raybeta1.ledger.account.Account;
import io.github.raybeta1.ledger.account.AccountRepository;
import io.github.raybeta1.ledger.account.AccountType;
import io.github.raybeta1.ledger.account.LedgerEntry;
import io.github.raybeta1.ledger.account.LedgerEntry.Direction;
import io.github.raybeta1.ledger.account.LedgerEntryRepository;
import io.github.raybeta1.ledger.outbox.OutboxWriter;
import io.github.raybeta1.ledger.web.BadRequestException;
import io.github.raybeta1.ledger.web.NotFoundException;
import io.github.raybeta1.ledger.metrics.CommitCounters;
import io.github.raybeta1.ledger.idempotency.StoredIdempotencyException;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferResponse;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Posts double-entry transfers. Each transfer, in one database transaction:
 * locks both account rows, moves the balance, writes a DEBIT and a CREDIT entry
 * of the same amount, and appends a TransferPosted event to the outbox.
 */
@Service
public class TransferService {

    private final AccountRepository accounts;
    private final LedgerEntryRepository entries;
    private final EntityManager em;
    private final OutboxWriter outbox;
    private final Counter posted;

    public TransferService(AccountRepository accounts, LedgerEntryRepository entries, EntityManager em,
                           OutboxWriter outbox, MeterRegistry meters) {
        this.accounts = accounts;
        this.entries = entries;
        this.em = em;
        this.outbox = outbox;
        this.posted = Counter.builder("ledger.transfers.posted").register(meters);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Transfer post(TransferKind kind, UUID fromId, UUID toId, long amount, String currency) {
        if (fromId.equals(toId)) {
            throw new BadRequestException("cannot transfer to the same account");
        }
        if (amount <= 0) {
            throw new BadRequestException("amount must be positive");
        }

        // Lock rows in a single global order (ascending account ID). Two
        // transfers A->B and B->A then both lock min(A,B) first, so they
        // queue instead of deadlocking, and no update can be lost.
        UUID first = fromId.compareTo(toId) < 0 ? fromId : toId;
        UUID second = first.equals(fromId) ? toId : fromId;
        Account a = lock(first);
        Account b = lock(second);
        Account from = a.getId().equals(fromId) ? a : b;
        Account to = from == a ? b : a;

        if (to.getType() != AccountType.USER
                || (kind == TransferKind.TRANSFER && from.getType() != AccountType.USER)
                || (kind == TransferKind.DEPOSIT && (from.getType() != AccountType.SYSTEM
                        || !Account.FUNDING_OWNER.equals(from.getOwner())))) {
            throw new BadRequestException("invalid account types for " + kind);
        }

        if (!from.getCurrency().equals(currency) || !to.getCurrency().equals(currency)) {
            throw new BadRequestException("currency mismatch: transfer is " + currency + ", accounts are "
                    + from.getCurrency() + " and " + to.getCurrency());
        }

        from.debit(amount); // throws InsufficientFundsException for customer accounts
        to.credit(amount);

        Instant now = Instant.now();
        Transfer t = new Transfer(UUID.randomUUID(), kind, fromId, toId, amount, currency, now);
        em.persist(t);
        entries.save(new LedgerEntry(t.getId(), fromId, Direction.DEBIT, amount, now));
        entries.save(new LedgerEntry(t.getId(), toId, Direction.CREDIT, amount, now));

        UUID eventId = UUID.randomUUID();
        outbox.append("Transfer", t.getId(), TransferPostedEvent.TYPE, eventId,
                new TransferPostedEvent(eventId, t.getId(), kind, fromId, toId, amount, currency, now));
        CommitCounters.incrementAfterCommit(posted);
        return t;
    }

    /**
     * Validate the immutable receipt against both the current request and the
     * durable posting. Do not substitute the current settlement status for
     * the original POSTED response. This also checks historical receipts
     * that predate the integrity digest.
     */
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public void verifyReplay(TransferResponse receipt, TransferKind kind, UUID fromId,
                             UUID toId, long amount, String currency) {
        if (receipt.kind() != kind || !fromId.equals(receipt.fromAccountId())
                || !toId.equals(receipt.toAccountId()) || amount != receipt.amount()
                || !currency.equals(receipt.currency()) || receipt.status() != TransferStatus.POSTED) {
            throw new StoredIdempotencyException("stored response does not match its posting request");
        }
        Transfer stored = em.find(Transfer.class, receipt.id());
        if (stored == null || stored.getKind() != kind || !fromId.equals(stored.getFromAccountId())
                || !toId.equals(stored.getToAccountId()) || stored.getAmount() != amount
                || !currency.equals(stored.getCurrency())
                // PostgreSQL persists microseconds; the initial response may contain nanoseconds.
                || Duration.between(stored.getCreatedAt(), receipt.createdAt()).abs()
                        .compareTo(Duration.ofNanos(1_000)) >= 0) {
            throw new StoredIdempotencyException("stored response does not match the durable posting");
        }
    }

    /**
     * Callers must not have loaded these Account entities earlier in the same
     * transaction: the locking query would then return the stale managed
     * instance. Use the repository's projection queries for pre-checks.
     */
    private Account lock(UUID id) {
        return accounts.findByIdForUpdate(id).orElseThrow(() -> new NotFoundException("account " + id + " not found"));
    }
}
