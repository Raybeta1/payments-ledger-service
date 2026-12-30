package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

class SecurityAndRateLimitTest extends IntegrationTest {

    @Test
    void requestsWithoutTokenAreRejected() {
        assertThat(http.exchange("/api/accounts", HttpMethod.GET, new HttpEntity<>(headers(null)), String.class)
                .getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void devEndpointRejectsMalformedPrincipalsAndRolesBeforeMinting() {
        for (Map<String, Object> request : List.<Map<String, Object>>of(
                Map.of("subject", "x".repeat(101), "roles", List.of("USER")),
                Map.of("subject", "bad" + (char) 0 + "name", "roles", List.of("USER")),
                Map.of("subject", "alice", "roles", List.of("UNKNOWN")),
                Map.of("subject", "alice", "roles", List.of()))) {
            assertThat(call(HttpMethod.POST, "/auth/token", null, request, null).getStatusCode())
                    .isEqualTo(HttpStatus.BAD_REQUEST);
        }
        var valid = call(HttpMethod.POST, "/auth/token", null,
                Map.of("subject", uniqueUser("dev"), "roles", List.of("USER")), null);
        assertThat(valid.getStatusCode()).isEqualTo(HttpStatus.OK);
        var accounts = http.exchange("/api/accounts", HttpMethod.GET,
                new HttpEntity<>(headers((String) valid.getBody().get("token"))), List.class);
        assertThat(accounts.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(accounts.getBody()).isEmpty();
    }

    @Test
    void tamperedTokenIsRejected() {
        String t = token(uniqueUser("u"));
        String forged = t.substring(0, t.length() - 4) + "AAAA";
        assertThat(http.exchange("/api/accounts", HttpMethod.GET, new HttpEntity<>(headers(forged)), String.class)
                .getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void usersCannotSpendFromOtherUsersAccounts() {
        String alice = token(uniqueUser("alice")), mallory = token(uniqueUser("mallory"));
        UUID victim = openAccount(alice);
        UUID thief = openAccount(mallory);
        deposit(victim, 1_000);

        var r = transfer(mallory, UUID.randomUUID().toString(), victim, thief, 500);

        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(balance(victim)).isEqualTo(1_000);
        assertThat(call(HttpMethod.GET, "/api/accounts/" + victim, mallory, null, null).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void onlyAdminsCanDepositOrAudit() {
        String user = token(uniqueUser("u"));
        UUID acct = openAccount(user);
        assertThat(call(HttpMethod.POST, "/api/accounts/" + acct + "/deposits", user, Map.of("amount", 5),
                "k1").getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(HttpMethod.GET, "/api/admin/ledger/verify", user, null, null).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);

        var report = call(HttpMethod.GET, "/api/admin/ledger/verify", adminToken(), null, null);
        assertThat(report.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(report.getBody().get("consistent")).isEqualTo(true);
    }

    @Test
    void validationErrorsAreBadRequests() {
        String t = token(uniqueUser("u"));
        UUID a = openAccount(t), b = openAccount(t);
        assertThat(transfer(t, "k", a, b, -5).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(transfer(t, "k2", a, a, 5).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void unexpectedPersistenceFailureReturnsServerErrorWithoutExposingInternalDetails() {
        String owner = token(uniqueUser("error-owner"));
        UUID from = openAccount(owner), to = openAccount(owner), transferId = UUID.randomUUID();
        // The schema permits unknown statuses so the admin audit can report them.
        // Reading such a transfer through JPA fails to map the enum.
        jdbc.update("""
                insert into transfers (id, kind, from_account_id, to_account_id, amount, currency, status, created_at)
                values (?, 'TRANSFER', ?, ?, 1, 'USD', 'INTERNAL_TEST_STATUS', statement_timestamp())
                """, transferId, from, to);
        try {
            var response = http.exchange("/api/transfers/" + transferId, HttpMethod.GET,
                    new HttpEntity<>(headers(owner)), String.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(response.getBody()).isNotNull()
                    .doesNotContain("INTERNAL_TEST_STATUS", "Exception", "stackTrace", "trace");
        } finally {
            jdbc.update("delete from transfers where id = ?", transferId);
        }
    }

    @Test
    void directErrorEndpointIsNotOpenedToAuthenticatedUsers() {
        var response = http.exchange("/error", HttpMethod.GET,
                new HttpEntity<>(headers(token(uniqueUser("error-direct")))), String.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void burstAboveBucketCapacityIsThrottled() {
        String t = token(uniqueUser("burst"));
        int ok = 0, limited = 0;
        String retryAfter = null;
        for (int i = 0; i < 150; i++) {
            var r = http.exchange("/api/accounts", HttpMethod.GET, new HttpEntity<>(headers(t)), String.class);
            if (r.getStatusCode() == HttpStatus.TOO_MANY_REQUESTS) {
                limited++;
                retryAfter = r.getHeaders().getFirst("Retry-After");
            } else {
                ok++;
            }
        }
        assertThat(ok).isGreaterThanOrEqualTo(60); // the burst capacity
        assertThat(limited).isPositive();
        assertThat(retryAfter).isNotNull();
        // Other users have their own buckets.
        assertThat(http.exchange("/api/accounts", HttpMethod.GET, new HttpEntity<>(headers(token(uniqueUser("other")))),
                String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
}
