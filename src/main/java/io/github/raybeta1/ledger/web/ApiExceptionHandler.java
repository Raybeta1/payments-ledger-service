package io.github.raybeta1.ledger.web;

import io.github.raybeta1.ledger.account.BalanceLimitExceededException;
import io.github.raybeta1.ledger.account.InsufficientFundsException;
import io.github.raybeta1.ledger.idempotency.IdempotencyKeyReusedException;
import io.github.raybeta1.ledger.idempotency.StoredIdempotencyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.net.URI;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Maps domain errors to RFC 9457 problem details. */
@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private static ProblemDetail problem(HttpStatus status, String type, String detail) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(status, detail);
        p.setType(URI.create("https://ledger.example/problems/" + type));
        p.setTitle(type.replace('-', ' '));
        return p;
    }

    @ExceptionHandler(BalanceLimitExceededException.class)
    ProblemDetail balanceLimit(BalanceLimitExceededException e) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "balance-limit-exceeded", e.getMessage());
    }

    @ExceptionHandler(InsufficientFundsException.class)
    ProblemDetail insufficientFunds(InsufficientFundsException e) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "insufficient-funds", e.getMessage());
    }

    @ExceptionHandler(IdempotencyKeyReusedException.class)
    ProblemDetail keyReused(IdempotencyKeyReusedException e) {
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, "idempotency-key-reused", e.getMessage());
    }

    @ExceptionHandler(StoredIdempotencyException.class)
    ProblemDetail storedIdempotency(StoredIdempotencyException e) {
        // Avoid forwarding to /error, which is denied by the API security rules.
        // Never include the stored response or the idempotency key.
        log.error("Idempotency integrity failure: {}", e.getMessage());
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "idempotency-response-unavailable",
                "the stored response could not be completed or replayed safely; retain the original key");
    }

    @ExceptionHandler(NotFoundException.class)
    ProblemDetail notFound(NotFoundException e) {
        return problem(HttpStatus.NOT_FOUND, "not-found", e.getMessage());
    }

    @ExceptionHandler(BadRequestException.class)
    ProblemDetail badRequest(BadRequestException e) {
        return problem(HttpStatus.BAD_REQUEST, "bad-request", e.getMessage());
    }

    @ExceptionHandler({DataIntegrityViolationException.class, PessimisticLockingFailureException.class})
    ProblemDetail conflict(RuntimeException e) {
        return problem(HttpStatus.CONFLICT, "conflict", "concurrent update conflict, retry the request");
    }
}
