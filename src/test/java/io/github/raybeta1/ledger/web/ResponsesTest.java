package io.github.raybeta1.ledger.web;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.idempotency.IdempotentResult;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ResponsesTest {
    @Test
    void newWriteReturnsTheCreatedResponseAndMarksItAsNotReplayed() {
        var body = Map.of("id", "transfer-1");
        var response = Responses.idempotent(new IdempotentResult<>(201, body, false));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("false");
        assertThat(response.getBody()).isEqualTo(body);
    }

    @Test
    void replayPreservesTheOriginalStatusAndBody() {
        var stored = Map.of("id", "transfer-1", "status", "POSTED");
        var response = Responses.idempotent(new IdempotentResult<>(201, stored, true));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(response.getBody()).isEqualTo(stored);
    }
}
