package io.github.raybeta1.ledger.web;

import io.github.raybeta1.ledger.idempotency.IdempotentResult;
import org.springframework.http.ResponseEntity;

public final class Responses {
    private Responses() {}

    public static <T> ResponseEntity<T> idempotent(IdempotentResult<T> r) {
        return ResponseEntity.status(r.status())
                .header("Idempotent-Replayed", String.valueOf(r.replayed()))
                .body(r.body());
    }
}
