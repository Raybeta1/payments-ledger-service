package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;

class TransferStatusReadTest extends IntegrationTest {
    @Test
    void retryPreservesPostingResponseWhileGetShowsLiveSettlementState() {
        String owner = token(uniqueUser("live-status"));
        UUID from = openAccount(owner);
        UUID to = openAccount(owner);
        deposit(from, 400);
        String key = UUID.randomUUID().toString();

        var original = transfer(owner, key, from, to, 100);
        assertThat(original.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String id = (String) original.getBody().get("id");
        assertThat(original.getBody().get("status")).isEqualTo("POSTED");
        await().atMost(Duration.ofSeconds(20)).until(() -> status(UUID.fromString(id)).equals("SETTLED"));

        var live = call(HttpMethod.GET, "/api/transfers/" + id, owner, null, null);
        var replay = transfer(owner, key, from, to, 100);
        assertThat(live.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(live.getBody().get("status")).isEqualTo("SETTLED");
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.getBody()).isEqualTo(original.getBody());
    }
}
