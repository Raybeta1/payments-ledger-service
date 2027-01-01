package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

class DepositReplayTest extends IntegrationTest {
    @Test
    void legacyDepositReceiptCannotClaimTheWrongCurrencyFundingSource() {
        String user = uniqueUser("legacy-deposit");
        String admin = token(user, "ADMIN");
        UUID target = openAccount(admin), wrongSource = openAccount(admin);
        String key = UUID.randomUUID().toString();
        String path = "/api/accounts/" + target + "/deposits";
        var request = Map.of("amount", 250);
        var original = call(HttpMethod.POST, path, admin, request, key);
        assertThat(original.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var storedReceipt = jdbc.queryForMap(
                "select response_body, response_digest from idempotency_keys where principal = ? and idem_key = ?",
                user, key);
        try {
            jdbc.update("""
                    update idempotency_keys set response_digest = null,
                        response_body = jsonb_set(response_body::jsonb, '{fromAccountId}', to_jsonb(?::text))::text
                    where principal = ? and idem_key = ?
                    """, wrongSource.toString(), user, key);

            var replay = call(HttpMethod.POST, path, admin, request, key);
            assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(replay.getBody().get("type"))
                    .isEqualTo("https://ledger.example/problems/idempotency-response-unavailable");
            assertThat(balance(target)).isEqualTo(250);
            assertThat(balance(wrongSource)).isZero();
            assertThat(jdbc.queryForObject("select count(*) from transfers where to_account_id = ?", Long.class, target))
                    .isEqualTo(1L);
        } finally {
            jdbc.update("update idempotency_keys set response_body = ?, response_digest = ? where principal = ? and idem_key = ?",
                    storedReceipt.get("response_body"), storedReceipt.get("response_digest"), user, key);
        }
    }

    @Test
    void sameAdminAndKeyReplayOneDepositAndRejectADifferentRecipient() {
        String user = token(uniqueUser("deposit"));
        String admin = adminToken();
        var first = openAccount(user);
        var second = openAccount(user);
        String key = UUID.randomUUID().toString();
        var body = Map.of("amount", 250);
        String firstPath = "/api/accounts/" + first + "/deposits";

        var original = call(HttpMethod.POST, firstPath, admin, body, key);
        var replay = call(HttpMethod.POST, firstPath, admin, body, key);
        var differentRecipient = call(HttpMethod.POST, "/api/accounts/" + second + "/deposits", admin, body, key);

        assertThat(original.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.getBody().get("id")).isEqualTo(original.getBody().get("id"));
        assertThat(differentRecipient.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(balance(first)).isEqualTo(250);
        assertThat(balance(second)).isZero();
    }
}
