package io.github.raybeta1.ledger.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.raybeta1.ledger.account.AccountRepository;
import io.github.raybeta1.ledger.idempotency.IdempotencyService;
import io.github.raybeta1.ledger.security.Caller;
import io.github.raybeta1.ledger.web.NotFoundException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TransferAppServiceTest {
    private final TransferRepository repo = mock(TransferRepository.class);
    private final AccountRepository accounts = mock(AccountRepository.class);
    private final TransferAppService service = new TransferAppService(mock(TransferService.class), repo, accounts,
            mock(IdempotencyService.class));
    private final Transfer transfer = new Transfer(UUID.randomUUID(), TransferKind.TRANSFER, UUID.randomUUID(),
            UUID.randomUUID(), 250, "USD", Instant.EPOCH);

    @BeforeEach
    void existingTransfer() {
        when(repo.findById(transfer.getId())).thenReturn(Optional.of(transfer));
    }

    @Test
    void senderAndRecipientCanReadButAnUnrelatedCallerGetsNotFound() {
        when(accounts.findOwnerById(transfer.getFromAccountId())).thenReturn(Optional.of("alice"));
        when(accounts.findOwnerById(transfer.getToAccountId())).thenReturn(Optional.of("bob"));

        assertThat(service.get(new Caller("alice", false), transfer.getId()).id()).isEqualTo(transfer.getId());
        assertThat(service.get(new Caller("bob", false), transfer.getId()).amount()).isEqualTo(250);
        assertThatThrownBy(() -> service.get(new Caller("charlie", false), transfer.getId()))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void adminCanReadWithoutResolvingTheAccountOwners() {
        assertThat(service.get(new Caller("admin", true), transfer.getId()).id()).isEqualTo(transfer.getId());
        verifyNoInteractions(accounts);
    }
}
