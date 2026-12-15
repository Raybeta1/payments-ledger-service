package io.github.raybeta1.ledger.account;

import io.github.raybeta1.ledger.account.AccountDtos.AccountResponse;
import io.github.raybeta1.ledger.account.AccountDtos.CreateAccountRequest;
import io.github.raybeta1.ledger.account.AccountDtos.DepositRequest;
import io.github.raybeta1.ledger.account.AccountDtos.EntryResponse;
import io.github.raybeta1.ledger.idempotency.IdempotentResult;
import io.github.raybeta1.ledger.security.Caller;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferResponse;
import io.github.raybeta1.ledger.web.Responses;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/accounts")
public class AccountController {

    private final AccountService accounts;

    public AccountController(AccountService accounts) {
        this.accounts = accounts;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse create(Authentication auth, @Valid @RequestBody CreateAccountRequest req) {
        return accounts.create(Caller.from(auth), req);
    }

    @GetMapping
    public List<AccountResponse> list(Authentication auth) {
        return accounts.list(Caller.from(auth));
    }

    @GetMapping("/{id}")
    public AccountResponse get(Authentication auth, @PathVariable UUID id) {
        return accounts.get(Caller.from(auth), id);
    }

    @GetMapping("/{id}/entries")
    public List<EntryResponse> entries(Authentication auth, @PathVariable UUID id,
                                       @RequestParam(defaultValue = "50") int limit,
                                       @RequestParam(required = false) Long beforeId) {
        return accounts.entries(Caller.from(auth), id, limit, beforeId);
    }

    @PostMapping("/{id}/deposits")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<TransferResponse> deposit(Authentication auth, @PathVariable UUID id,
                                                    @RequestHeader("Idempotency-Key") String key,
                                                    @Valid @RequestBody DepositRequest req) {
        IdempotentResult<TransferResponse> r = accounts.deposit(Caller.from(auth), id, key, req);
        return Responses.idempotent(r);
    }
}
