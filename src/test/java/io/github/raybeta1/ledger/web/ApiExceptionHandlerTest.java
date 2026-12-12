package io.github.raybeta1.ledger.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.account.BalanceLimitExceededException;
import io.github.raybeta1.ledger.account.InsufficientFundsException;
import io.github.raybeta1.ledger.idempotency.IdempotencyKeyReusedException;
import java.net.URI;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.PessimisticLockingFailureException;

class ApiExceptionHandlerTest {
    private final ApiExceptionHandler handler = new ApiExceptionHandler();

    @Test
    void insufficientBalanceAndReusedKeysHaveDistinctMachineReadableTypes() {
        var balance = handler.insufficientFunds(new InsufficientFundsException(UUID.randomUUID(), 10, 20));
        var key = handler.keyReused(new IdempotencyKeyReusedException("checkout"));
        assertThat(balance.getStatus()).isEqualTo(422);
        assertThat(balance.getType()).isEqualTo(URI.create("https://ledger.example/problems/insufficient-funds"));
        assertThat(key.getStatus()).isEqualTo(422);
        assertThat(key.getType()).isEqualTo(URI.create("https://ledger.example/problems/idempotency-key-reused"));
    }

    @Test
    void retryableConflictDoesNotReturnInternalDatabaseDetails() {
        var conflict = handler.conflict(new PessimisticLockingFailureException("internal lock diagnostic"));
        assertThat(conflict.getStatus()).isEqualTo(409);
        assertThat(conflict.getDetail()).isEqualTo("concurrent update conflict, retry the request");
    }

    @Test
    void balanceRangeErrorsAreNotReportedAsRetryableConflicts() {
        var result = handler.balanceLimit(new BalanceLimitExceededException());
        assertThat(result.getStatus()).isEqualTo(422);
        assertThat(result.getType()).isEqualTo(URI.create("https://ledger.example/problems/balance-limit-exceeded"));
        assertThat(result.getDetail()).contains("balance range");
    }
}
