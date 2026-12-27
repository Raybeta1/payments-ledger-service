package io.github.raybeta1.ledger.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.account.AccountDtos.CreateAccountRequest;
import io.github.raybeta1.ledger.account.AccountDtos.DepositRequest;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferRequest;
import jakarta.validation.Validation;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class RequestValidationTest {
    private static Set<String> invalidFields(Object request) {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            return factory.getValidator().validate(request).stream()
                    .map(v -> v.getPropertyPath().toString())
                    .collect(Collectors.toSet());
        }
    }

    @Test
    void transferRequiresBothAccountsPositiveMinorUnitsAndUppercaseCurrency() {
        assertThat(invalidFields(new TransferRequest(null, null, 0, "usd")))
                .containsExactlyInAnyOrder("fromAccountId", "toAccountId", "amount", "currency");
        assertThat(invalidFields(new TransferRequest(UUID.randomUUID(), UUID.randomUUID(), 1, "USD"))).isEmpty();
    }

    @Test
    void accountAndDepositValidationDifferFromTransferValidation() {
        assertThat(invalidFields(new CreateAccountRequest(null, null))).isEmpty();
        assertThat(invalidFields(new CreateAccountRequest("usd", "x".repeat(101))))
                .containsExactlyInAnyOrder("currency", "owner");
        assertThat(invalidFields(new CreateAccountRequest("USD", "bad" + (char) 0 + "owner")))
                .containsExactly("owner");
        assertThat(invalidFields(new CreateAccountRequest("USD", ""))).isEmpty();
        assertThat(invalidFields(new DepositRequest(-1))).containsExactly("amount");
    }
}
