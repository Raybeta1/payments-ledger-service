package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.security.TokenService;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

/** Base class: one shared Spring context and one set of containers for all integration tests. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "ledger.security.dev-token-endpoint=true",
        "ledger.rate-limit.capacity=60",
        "ledger.rate-limit.refill-per-second=30",
        "ledger.outbox.poll-interval-ms=50",
        "ledger.settlement.initial-backoff=PT0.05S",
        "ledger.settlement.max-retries=3",
        "spring.datasource.hikari.maximum-pool-size=40",
})
@Import(TestcontainersConfiguration.class)
public abstract class IntegrationTest {

    @Autowired protected TestRestTemplate http;
    @Autowired protected TokenService tokens;
    @Autowired protected JdbcTemplate jdbc;

    protected String token(String user, String... roles) {
        return tokens.issue(user, List.of(roles.length == 0 ? new String[] {"USER"} : roles));
    }

    /** A fresh admin identity per call, so test setup never trips the per-principal rate limit. */
    protected String adminToken() {
        return token(uniqueUser("admin"), "ADMIN");
    }

    protected static String uniqueUser(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected HttpHeaders headers(String token) {
        HttpHeaders h = new HttpHeaders();
        h.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            h.setBearerAuth(token);
        }
        return h;
    }

    @SuppressWarnings("rawtypes")
    protected ResponseEntity<Map> call(HttpMethod method, String path, String token, Object body, String idemKey) {
        HttpHeaders h = headers(token);
        if (idemKey != null) {
            h.set("Idempotency-Key", idemKey);
        }
        return http.exchange(path, method, new HttpEntity<>(body, h), Map.class);
    }

    protected UUID openAccount(String userToken) {
        var r = call(HttpMethod.POST, "/api/accounts", userToken, Map.of("currency", "USD"), null);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return UUID.fromString((String) r.getBody().get("id"));
    }

    protected void deposit(UUID account, long amount) {
        var r = call(HttpMethod.POST, "/api/accounts/" + account + "/deposits", adminToken(),
                Map.of("amount", amount), UUID.randomUUID().toString());
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @SuppressWarnings("rawtypes")
    protected ResponseEntity<Map> transfer(String token, String key, UUID from, UUID to, long amount) {
        return call(HttpMethod.POST, "/api/transfers", token,
                Map.of("fromAccountId", from, "toAccountId", to, "amount", amount, "currency", "USD"), key);
    }

    protected long balance(UUID account) {
        return jdbc.queryForObject("select balance from accounts where id = ?", Long.class, account);
    }

    protected String status(UUID transfer) {
        return jdbc.queryForObject("select status from transfers where id = ?", String.class, transfer);
    }
}
