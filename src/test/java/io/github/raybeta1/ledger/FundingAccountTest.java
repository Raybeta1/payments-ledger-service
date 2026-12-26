package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

/** Funding accounts are internal to deposits, not ordinary payment endpoints. */
class FundingAccountTest extends IntegrationTest {
    @Test
    void matchingTheReservedOwnerNameDoesNotGrantAccessToSystemFundsOrDepositRecords() {
        String admin = adminToken();
        UUID customer = openAccount(token(uniqueUser("reserved-owner")));
        var deposit = call(HttpMethod.POST, "/api/accounts/" + customer + "/deposits", admin,
                Map.of("amount", 10), UUID.randomUUID().toString());
        assertThat(deposit.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID funding = jdbc.queryForObject("""
                select id from accounts where owner = 'SYSTEM:FUNDING' and currency = 'USD' and type = 'SYSTEM'
                """, UUID.class);
        String reserved = token("SYSTEM:FUNDING");
        assertThat(call(HttpMethod.GET, "/api/accounts/" + funding, reserved, null, null).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(HttpMethod.GET, "/api/transfers/" + deposit.getBody().get("id"),
                reserved, null, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        var directory = http.exchange("/api/accounts", HttpMethod.GET, new HttpEntity<>(headers(reserved)), List.class);
        assertThat(directory.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(directory.getBody()).isEmpty();
        assertThat(call(HttpMethod.POST, "/api/accounts", admin,
                Map.of("owner", "SYSTEM:FUNDING", "currency", "USD"), null).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void rejectedFundingTransferReleasesItsKeyForACorrectedPayment() {
        String admin = adminToken();
        UUID from = openAccount(admin), to = openAccount(admin);
        deposit(from, 100);
        UUID funding = jdbc.queryForObject("""
                select id from accounts where owner = 'SYSTEM:FUNDING' and currency = 'USD' and type = 'SYSTEM'
                """, UUID.class);
        String key = UUID.randomUUID().toString();
        assertThat(transfer(admin, key, funding, to, 10).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(transfer(admin, key, from, to, 10).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(transfer(admin, key, from, to, 10).getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(balance(from)).isEqualTo(90);
        assertThat(balance(to)).isEqualTo(10);
    }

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
