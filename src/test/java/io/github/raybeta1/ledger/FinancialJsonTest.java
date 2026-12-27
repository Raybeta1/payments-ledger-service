package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

class FinancialJsonTest extends IntegrationTest {
    @Test
    void aSecondJsonValueDoesNotGetSilentlyIgnoredAfterAPaymentRequest() {
        UUID to = openAccount(token(uniqueUser("trailing-json")));
        assertThat(call(HttpMethod.POST, "/api/accounts/" + to + "/deposits", adminToken(),
                "{\"amount\":10}{\"amount\":20}", UUID.randomUUID().toString()).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(balance(to)).isZero();
    }

    @Test
    void duplicateAmountPropertiesAreRejectedBeforeFundsMove() {
        String owner = token(uniqueUser("duplicate-json"));
        UUID from = openAccount(owner), to = openAccount(owner);
        deposit(from, 100);
        String bad = """
                {"fromAccountId":"%s","toAccountId":"%s","amount":10,"amount":20,"currency":"USD"}
                """.formatted(from, to);
        assertThat(call(HttpMethod.POST, "/api/transfers", owner, bad, UUID.randomUUID().toString())
                .getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(balance(from)).isEqualTo(100);
        assertThat(balance(to)).isZero();
    }

    @Test
    void fractionalMinorUnitsCannotBeSilentlyTruncatedDuringEitherWrite() {
        String owner = token(uniqueUser("fractional"));
        UUID from = openAccount(owner), to = openAccount(owner);
        deposit(from, 100);
        String bad = """
                {"fromAccountId":"%s","toAccountId":"%s","amount":10.9,"currency":"USD"}
                """.formatted(from, to);
        String key = UUID.randomUUID().toString();
        assertThat(call(HttpMethod.POST, "/api/transfers", owner, bad, key).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(HttpMethod.POST, "/api/accounts/" + to + "/deposits", adminToken(),
                "{\"amount\":10.9}", UUID.randomUUID().toString()).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(balance(from)).isEqualTo(100);
        assertThat(balance(to)).isZero();
        assertThat(transfer(owner, key, from, to, 10).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(balance(to)).isEqualTo(10);
    }
}
