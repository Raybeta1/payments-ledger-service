package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

class AccountStatementTest extends IntegrationTest {
    @Test
    void aLimitedStatementReturnsMostRecentPostingsInOrder() {
        String owner = token(uniqueUser("statement"));
        UUID from = openAccount(owner);
        UUID to = openAccount(owner);
        deposit(from, 500);
        var transfer = transfer(owner, UUID.randomUUID().toString(), from, to, 75);
        assertThat(transfer.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        var response = http.exchange("/api/accounts/" + from + "/entries?limit=2", HttpMethod.GET,
                new HttpEntity<>(headers(owner)), List.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        var entries = response.getBody();
        assertThat(entries).hasSize(2);
        var latest = (Map<?, ?>) entries.get(0);
        var earlier = (Map<?, ?>) entries.get(1);
        assertThat(latest.get("direction")).isEqualTo("DEBIT");
        assertThat(latest.get("transferId")).isEqualTo(transfer.getBody().get("id"));
        assertThat(earlier.get("direction")).isEqualTo("CREDIT");
        assertThat(((Number) latest.get("id")).longValue()).isGreaterThan(((Number) earlier.get("id")).longValue());
    }
}
