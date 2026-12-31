package io.github.raybeta1.ledger.transfer;

import io.github.raybeta1.ledger.account.AccountRepository;
import io.github.raybeta1.ledger.idempotency.IdempotencyService;
import io.github.raybeta1.ledger.idempotency.IdempotentResult;
import io.github.raybeta1.ledger.security.Caller;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferRequest;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferResponse;
import io.github.raybeta1.ledger.web.NotFoundException;
import java.util.UUID;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Authorization + idempotency around {@link TransferService}. */
@Service
public class TransferAppService {

    private final TransferService transfers;
    private final TransferRepository transferRepo;
    private final AccountRepository accounts;
    private final IdempotencyService idempotency;

    public TransferAppService(TransferService transfers, TransferRepository transferRepo, AccountRepository accounts,
                              IdempotencyService idempotency) {
        this.transfers = transfers;
        this.transferRepo = transferRepo;
        this.accounts = accounts;
        this.idempotency = idempotency;
    }

    @Transactional
    public IdempotentResult<TransferResponse> transfer(Caller caller, String key, TransferRequest req) {
        // Recheck current authorization even when the response is already stored.
        String owner = accounts.findOwnerById(req.fromAccountId())
                .orElseThrow(() -> new NotFoundException("account " + req.fromAccountId() + " not found"));
        if (!caller.canAccess(owner)) {
            throw new AccessDeniedException("you can only transfer from your own accounts");
        }
        return idempotency.execute(caller.name(), key, req, 201, TransferResponse.class,
                receipt -> transfers.verifyReplay(receipt, TransferKind.TRANSFER, req.fromAccountId(),
                        req.toAccountId(), req.amount(), req.currency()), () -> {
            Transfer t = transfers.post(TransferKind.TRANSFER, req.fromAccountId(), req.toAccountId(), req.amount(),
                    req.currency());
            return TransferResponse.from(t);
        });
    }

    @Transactional(readOnly = true)
    public TransferResponse get(Caller caller, UUID id) {
        Transfer t = transferRepo.findById(id).orElseThrow(() -> new NotFoundException("transfer " + id + " not found"));
        if (!caller.admin()) {
            boolean party = accounts.findOwnerById(t.getFromAccountId()).map(caller::canAccess).orElse(false)
                    || accounts.findOwnerById(t.getToAccountId()).map(caller::canAccess).orElse(false);
            if (!party) {
                throw new NotFoundException("transfer " + id + " not found");
            }
        }
        return TransferResponse.from(t);
    }
}
