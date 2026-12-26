package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

/** Funding accounts are internal to deposits, not ordinary payment endpoints. */
class FundingAccountTest extends IntegrationTest {
    @Test
    void evenAnAdminCannotUseTheFundingAccountAsAnOrdinaryTransferParty() {
        String owner = token(uniqueUser("funding-boundary"));
        String admin = adminToken();
        UUID customer = openAccount(owner);
        deposit(customer, 100);
        UUID funding = jdbc.queryForObject("""
                select id from accounts where owner = 'SYSTEM:FUNDING' and currency = 'USD' and type = 'SYSTEM'
                """, UUID.class);
        long fundingBefore = balance(funding);

        assertThat(transfer(admin, UUID.randomUUID().toString(), funding, customer, 10).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(transfer(admin, UUID.randomUUID().toString(), customer, funding, 10).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(balance(customer)).isEqualTo(100);
        assertThat(balance(funding)).isEqualTo(fundingBefore);

        var response = call(HttpMethod.POST, "/api/accounts/" + funding + "/deposits", admin,
                Map.of("amount", 10), UUID.randomUUID().toString());
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(balance(funding)).isEqualTo(fundingBefore);
    }
}
