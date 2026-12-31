package io.github.raybeta1.ledger.account;

import io.github.raybeta1.ledger.account.AccountDtos.AccountResponse;
import io.github.raybeta1.ledger.account.AccountDtos.CreateAccountRequest;
import io.github.raybeta1.ledger.account.AccountDtos.DepositRequest;
import io.github.raybeta1.ledger.account.AccountDtos.EntryResponse;
import io.github.raybeta1.ledger.idempotency.IdempotencyService;
import io.github.raybeta1.ledger.idempotency.IdempotentResult;
import io.github.raybeta1.ledger.idempotency.StoredIdempotencyException;
import io.github.raybeta1.ledger.security.Caller;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferResponse;
import io.github.raybeta1.ledger.transfer.TransferKind;
import io.github.raybeta1.ledger.transfer.TransferService;
import io.github.raybeta1.ledger.web.BadRequestException;
import io.github.raybeta1.ledger.web.NotFoundException;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {

    public static final String FUNDING_OWNER = Account.FUNDING_OWNER;

    private final AccountRepository accounts;
    private final LedgerEntryRepository entries;
    private final TransferService transfers;
    private final IdempotencyService idempotency;
    private final JdbcTemplate jdbc;
    private final EntityManager em;

    public AccountService(AccountRepository accounts, LedgerEntryRepository entries, TransferService transfers,
                          IdempotencyService idempotency, JdbcTemplate jdbc, EntityManager em) {
        this.accounts = accounts;
        this.entries = entries;
        this.transfers = transfers;
        this.idempotency = idempotency;
        this.jdbc = jdbc;
        this.em = em;
    }

    @Transactional
    public AccountResponse create(Caller caller, CreateAccountRequest req) {
        String owner = req.owner() == null || req.owner().isBlank() ? caller.name() : req.owner();
        if (!caller.canAccess(owner)) {
            throw new AccessDeniedException("only admins can open accounts for other users");
        }
        if (FUNDING_OWNER.equals(owner)) {
            throw new BadRequestException("the system funding owner is reserved");
        }
        String currency = req.currency() == null ? "USD" : req.currency();
        Account a = new Account(UUID.randomUUID(), owner, currency, AccountType.USER);
        em.persist(a);
        return AccountResponse.from(a);
    }

    @Transactional(readOnly = true)
    public AccountResponse get(Caller caller, UUID id) {
        return AccountResponse.from(readable(caller, id));
    }

    @Transactional(readOnly = true)
    public List<AccountResponse> list(Caller caller) {
        return accounts.findByOwnerOrderByCreatedAt(caller.name()).stream()
                .filter(a -> caller.canAccess(a.getOwner())).map(AccountResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public List<EntryResponse> entries(Caller caller, UUID id, int limit) {
        return entries(caller, id, limit, null);
    }

    @Transactional(readOnly = true)
    public List<EntryResponse> entries(Caller caller, UUID id, int limit, Long beforeId) {
        readable(caller, id);
        if (beforeId != null && beforeId < 1) {
            throw new BadRequestException("beforeId must be positive");
        }
        Limit pageSize = Limit.of(Math.clamp(limit, 1, 500));
        List<LedgerEntry> page = beforeId == null
                ? entries.findByAccountIdOrderByIdDesc(id, pageSize)
                : entries.findByAccountIdAndIdLessThanOrderByIdDesc(id, beforeId, pageSize);
        return page.stream().map(EntryResponse::from).toList();
    }

    /** Funds a customer account from the currency's system funding account (admin only). */
    @Transactional
    public IdempotentResult<TransferResponse> deposit(Caller caller, UUID accountId, String idempotencyKey,
                                                      DepositRequest req) {
        if (!caller.admin()) {
            throw new AccessDeniedException("only admins can deposit funds");
        }
        record DepositKey(UUID accountId, long amount) {}
        return idempotency.execute(caller.name(), idempotencyKey, new DepositKey(accountId, req.amount()), 201,
                TransferResponse.class, receipt -> verifyDepositReplay(receipt, accountId, req.amount()), () -> {
                    String currency = accounts.findCurrencyById(accountId)
                            .orElseThrow(() -> new NotFoundException("account " + accountId + " not found"));
                    return TransferResponse.from(transfers.post(TransferKind.DEPOSIT, fundingAccountId(currency),
                            accountId, req.amount(), currency));
                });
    }

    private void verifyDepositReplay(TransferResponse receipt, UUID accountId, long amount) {
        // Replay is a read: do not recreate a missing system funding account.
        String currency = accounts.findCurrencyById(accountId)
                .orElseThrow(() -> new StoredIdempotencyException("stored deposit account unavailable"));
        UUID fundingId = accounts.findIdByOwnerAndCurrencyAndType(FUNDING_OWNER, currency, AccountType.SYSTEM)
                .orElseThrow(() -> new StoredIdempotencyException("stored deposit funding account unavailable"));
        transfers.verifyReplay(receipt, TransferKind.DEPOSIT, fundingId, accountId, amount, currency);
    }

    private UUID fundingAccountId(String currency) {
        jdbc.update("""
                insert into accounts (id, owner, currency, type, balance)
                values (?, ?, ?, 'SYSTEM', 0)
                on conflict (owner, currency) where type = 'SYSTEM' do nothing
                """, UUID.randomUUID(), FUNDING_OWNER, currency);
        return accounts.findIdByOwnerAndCurrencyAndType(FUNDING_OWNER, currency, AccountType.SYSTEM).orElseThrow();
    }

    private Account readable(Caller caller, UUID id) {
        Account a = accounts.findById(id).orElseThrow(() -> new NotFoundException("account " + id + " not found"));
        if (!caller.canAccess(a.getOwner())) {
            // Don't reveal that someone else's account exists.
            throw new NotFoundException("account " + id + " not found");
        }
        return a;
    }
}
