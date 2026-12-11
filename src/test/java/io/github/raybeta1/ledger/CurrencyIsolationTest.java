package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

class CurrencyIsolationTest extends IntegrationTest {
    @Test
    void depositsUseCurrencySpecificFundingAndTransfersDoNotMixCurrencies() {
        String user = token(uniqueUser("currency"));
        UUID usd = openAccount(user);
        var eurResponse = call(HttpMethod.POST, "/api/accounts", user, Map.of("currency", "EUR"), null);
        assertThat(eurResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID eur = UUID.fromString((String) eurResponse.getBody().get("id"));

        deposit(usd, 500);
        deposit(eur, 300);
        assertThat(fundingCurrency(usd)).isEqualTo("USD");
        assertThat(fundingCurrency(eur)).isEqualTo("EUR");

        var rejected = transfer(user, UUID.randomUUID().toString(), usd, eur, 100);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(balance(usd)).isEqualTo(500);
        assertThat(balance(eur)).isEqualTo(300);
    }

    private String fundingCurrency(UUID destination) {
        return jdbc.queryForObject("""
                select a.currency from transfers t join accounts a on a.id = t.from_account_id
                where t.to_account_id = ? and t.kind = 'DEPOSIT' and a.type = 'SYSTEM'
                """, String.class, destination);
    }
}
