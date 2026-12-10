package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class RejectedTransferTest extends IntegrationTest {
    @Test
    void insufficientFundsLeavesBalancesAndPostingTablesUnchanged() {
        String token = token(uniqueUser("unfunded"));
        UUID from = openAccount(token);
        UUID to = openAccount(token);

        var response = transfer(token, UUID.randomUUID().toString(), from, to, 250);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(balance(from)).isZero();
        assertThat(balance(to)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from transfers where from_account_id = ?", Long.class, from))
                .isZero();
        assertThat(jdbc.queryForObject("select count(*) from ledger_entries where account_id in (?, ?)",
                Long.class, from, to)).isZero();
        assertThat(jdbc.queryForObject("""
                select count(*) from outbox_events
                where payload::jsonb ->> 'fromAccountId' = ?
                """, Long.class, from.toString())).isZero();
    }
}
