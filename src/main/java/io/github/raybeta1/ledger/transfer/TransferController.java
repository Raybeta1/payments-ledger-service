package io.github.raybeta1.ledger.transfer;

import io.github.raybeta1.ledger.security.Caller;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferRequest;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferResponse;
import io.github.raybeta1.ledger.web.Responses;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/transfers")
public class TransferController {

    private final TransferAppService transfers;

    public TransferController(TransferAppService transfers) {
        this.transfers = transfers;
    }

    /** Requires an Idempotency-Key header; retries with the same key return the original response. */
    @PostMapping
    public ResponseEntity<TransferResponse> create(Authentication auth, @RequestHeader("Idempotency-Key") String key,
                                                   @Valid @RequestBody TransferRequest req) {
        return Responses.idempotent(transfers.transfer(Caller.from(auth), key, req));
    }

    @GetMapping("/{id}")
    public TransferResponse get(Authentication auth, @PathVariable UUID id) {
        return transfers.get(Caller.from(auth), id);
    }
}
