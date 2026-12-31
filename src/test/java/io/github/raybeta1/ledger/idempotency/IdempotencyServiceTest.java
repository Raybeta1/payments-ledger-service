package io.github.raybeta1.ledger.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;
import io.github.raybeta1.ledger.web.BadRequestException;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class IdempotencyServiceTest {
    @Test
    void responseDigestBindsEveryFieldAndAvoidsAmbiguousBoundaries() {
        String digest = IdempotencyService.responseDigest("a", "bc", "hash", 201, "{}");
        assertThat(digest).hasSize(64);
        assertThat(IdempotencyService.responseDigest("a", "bc", "hash", 201, "{}")).isEqualTo(digest);
        assertThat(IdempotencyService.responseDigest("ab", "c", "hash", 201, "{}")).isNotEqualTo(digest);
        assertThat(IdempotencyService.responseDigest("a", "bc", "other", 201, "{}")).isNotEqualTo(digest);
        assertThat(IdempotencyService.responseDigest("a", "bc", "hash", 200, "{}")).isNotEqualTo(digest);
        assertThat(IdempotencyService.responseDigest("a", "bc", "hash", 201, "{ }")).isNotEqualTo(digest);
    }

    @Test
    void nulInKeyIsRejectedBeforeDatabaseAccess() {
        var jdbc = mock(JdbcTemplate.class);
        var meters = new SimpleMeterRegistry();
        try {
            var service = new IdempotencyService(jdbc, new ObjectMapper(), meters);
            assertThatThrownBy(() -> service.execute("alice", "a" + (char) 0 + "b", "request", 201,
                    String.class, ignored -> {}, () -> "result")).isInstanceOf(BadRequestException.class);
            verifyNoInteractions(jdbc);
        } finally {
            meters.close();
        }
    }

    @Test
    void missingResponseUpdateMustAbortTheTransaction() {
        var jdbc = mock(JdbcTemplate.class);
        var meters = new SimpleMeterRegistry();
        try {
            when(jdbc.update(anyString(), eq("alice"), eq("key"), anyString())).thenReturn(1);
            when(jdbc.update(anyString(), eq(201), eq("\"result\""), anyString(), eq("alice"), eq("key"))).thenReturn(0);
            var service = new IdempotencyService(jdbc, new ObjectMapper(), meters);
            assertThatThrownBy(() -> service.execute("alice", "key", "request", 201, String.class, ignored -> {}, () -> "result"))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("could not store");
        } finally {
            meters.close();
        }
    }
}
