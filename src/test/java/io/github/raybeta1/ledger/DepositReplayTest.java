package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

class DepositReplayTest extends IntegrationTest {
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
