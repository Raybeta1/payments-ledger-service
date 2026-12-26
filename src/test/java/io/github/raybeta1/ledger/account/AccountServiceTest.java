package io.github.raybeta1.ledger.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.raybeta1.ledger.account.AccountDtos.CreateAccountRequest;
import io.github.raybeta1.ledger.account.AccountDtos.DepositRequest;
import io.github.raybeta1.ledger.idempotency.IdempotencyService;
import io.github.raybeta1.ledger.security.Caller;
import io.github.raybeta1.ledger.transfer.TransferService;
import io.github.raybeta1.ledger.web.NotFoundException;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Limit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;

class AccountServiceTest {
    private final AccountRepository accounts = mock(AccountRepository.class);
    private final LedgerEntryRepository entries = mock(LedgerEntryRepository.class);
    private final EntityManager em = mock(EntityManager.class);
    private final IdempotencyService idempotency = mock(IdempotencyService.class);
    private final AccountService service = new AccountService(accounts, entries, mock(TransferService.class),
            idempotency, mock(JdbcTemplate.class), em);
    private final Caller alice = new Caller("alice", false);

    @Test
    void defaultsToAnEmptyUsdAccountOwnedByTheCaller() {
        var response = service.create(alice, new CreateAccountRequest(null, " "));
        var account = ArgumentCaptor.forClass(Account.class);
        verify(em).persist(account.capture());
        assertThat(response.id()).isEqualTo(account.getValue().getId());
        assertThat(response.owner()).isEqualTo("alice");
        assertThat(response.currency()).isEqualTo("USD");
        assertThat(response.type()).isEqualTo(AccountType.USER);
        assertThat(response.balance()).isZero();
    }

    @Test
    void ordinaryCallersCannotCreateAccountsForAnotherOwner() {
        assertThatThrownBy(() -> service.create(alice, new CreateAccountRequest("USD", "bob")))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(em);
    }

    @Test
    void serviceRejectsNonAdminDepositsBeforeClaimingAnIdempotencyKey() {
        assertThatThrownBy(() -> service.deposit(alice, UUID.randomUUID(), "key", new DepositRequest(5)))
                .isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(idempotency, accounts, em);
    }

    @Test
    void statementLimitsAreClampedAtBothBoundaries() {
        var account = new Account(UUID.randomUUID(), "alice", "USD", AccountType.USER);
        when(accounts.findById(account.getId())).thenReturn(Optional.of(account));
        when(entries.findByAccountIdOrderByIdDesc(account.getId(), Limit.of(1))).thenReturn(List.of());
        when(entries.findByAccountIdOrderByIdDesc(account.getId(), Limit.of(500))).thenReturn(List.of());

        assertThat(service.entries(alice, account.getId(), -1)).isEmpty();
        assertThat(service.entries(alice, account.getId(), 999)).isEmpty();
        var limits = ArgumentCaptor.forClass(Limit.class);
        verify(entries, times(2)).findByAccountIdOrderByIdDesc(eq(account.getId()), limits.capture());
        assertThat(limits.getAllValues()).extracting(Limit::max).containsExactly(1, 500);
    }

    @Test
    void inaccessibleStatementDoesNotQueryEntries() {
        var account = new Account(UUID.randomUUID(), "bob", "USD", AccountType.USER);
        when(accounts.findById(account.getId())).thenReturn(Optional.of(account));
        assertThatThrownBy(() -> service.entries(alice, account.getId(), 50))
                .isInstanceOf(NotFoundException.class);
        verifyNoInteractions(entries);
    }
}
