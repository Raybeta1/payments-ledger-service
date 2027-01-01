package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class IdempotencyTest extends IntegrationTest {
    @Autowired MeterRegistry meters;

    @Test
    void retryWithSameKeyReplaysOriginalResponse() {
        String user = uniqueUser("idem");
        String t = token(user);
        UUID from = openAccount(t), to = openAccount(t);
        deposit(from, 1_000);
        String key = UUID.randomUUID().toString();

        var first = transfer(t, key, from, to, 300);
        var retry = transfer(t, key, from, to, 300);

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(retry.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(first.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("false");
        assertThat(retry.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(retry.getBody().get("id")).isEqualTo(first.getBody().get("id"));
        assertThat(balance(from)).isEqualTo(700); // debited once
    }

    @Test
    void replayCannotBypassCurrentSourceAccountAuthorization() {
        String name = uniqueUser("role-change");
        String admin = token(name, "ADMIN"), downgraded = token(name, "USER");
        String customer = token(uniqueUser("customer"));
        UUID from = openAccount(customer), to = openAccount(customer);
        deposit(from, 100);
        String key = UUID.randomUUID().toString();

        var first = transfer(admin, key, from, to, 20);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(transfer(downgraded, key, from, to, 20).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
        var replay = transfer(admin, key, from, to, 20);
        assertThat(replay.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.getBody().get("id")).isEqualTo(first.getBody().get("id"));
        assertThat(balance(from)).isEqualTo(80);
        assertThat(balance(to)).isEqualTo(20);
    }

    @Test
    void losingAdminRoleDoesNotPreventReplayOfAnOwnedTransfer() {
        String name = uniqueUser("owned-replay");
        String admin = token(name, "ADMIN"), user = token(name, "USER");
        UUID from = openAccount(user), to = openAccount(user);
        deposit(from, 100);
        String key = UUID.randomUUID().toString();
        var first = transfer(admin, key, from, to, 20);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var replay = transfer(user, key, from, to, 20);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.getBody().get("id")).isEqualTo(first.getBody().get("id"));
        assertThat(balance(from)).isEqualTo(80);
    }

    @Test
    void sameKeyWithDifferentBodyIsRejected() {
        String t = token(uniqueUser("idem"));
        UUID from = openAccount(t), to = openAccount(t);
        deposit(from, 1_000);
        String key = UUID.randomUUID().toString();
        transfer(t, key, from, to, 100);

        double failuresBefore = meters.counter("ledger.idempotency.replay.integrity.failures").count();
        double replaysBefore = meters.counter("ledger.idempotency.replays").count();
        var reused = transfer(t, key, from, to, 999);

        assertThat(reused.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(meters.counter("ledger.idempotency.replay.integrity.failures").count()).isEqualTo(failuresBefore);
        assertThat(meters.counter("ledger.idempotency.replays").count()).isEqualTo(replaysBefore);
        assertThat(balance(from)).isEqualTo(900);
    }

    @Test
    void incompleteStoredResponseFailsClosedWithoutPostingAgain() {
        String user = uniqueUser("corrupt-response");
        String t = token(user);
        UUID from = openAccount(t), to = openAccount(t);
        deposit(from, 100);
        String key = UUID.randomUUID().toString();
        var original = transfer(t, key, from, to, 20);
        assertThat(original.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String body = jdbc.queryForObject(
                "select response_body from idempotency_keys where principal = ? and idem_key = ?",
                String.class, user, key);
        String digest = jdbc.queryForObject(
                "select response_digest from idempotency_keys where principal = ? and idem_key = ?",
                String.class, user, key);
        try {
            // Exercise the decoder itself, not just the new checksum guard.
            jdbc.update("update idempotency_keys set response_digest = null where principal = ? and idem_key = ?",
                    user, key);
            for (String corrupt : java.util.Arrays.asList(null, "", "null", "{", "{}", body + " null")) {
                jdbc.update("update idempotency_keys set response_body = ? where principal = ? and idem_key = ?",
                        corrupt, user, key);
                var failedReplay = transfer(t, key, from, to, 20);
                assertThat(failedReplay.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
                assertThat(failedReplay.getBody().get("type"))
                        .isEqualTo("https://ledger.example/problems/idempotency-response-unavailable");
                assertThat(balance(from)).isEqualTo(80);
                assertThat(balance(to)).isEqualTo(20);
            }
            jdbc.update("update idempotency_keys set response_body = ?, status_code = 200 where principal = ? and idem_key = ?",
                    body, user, key);
            assertThat(transfer(t, key, from, to, 20).getStatusCode())
                    .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        } finally {
            jdbc.update("update idempotency_keys set response_body = ?, status_code = 201, response_digest = ? where principal = ? and idem_key = ?",
                    body, digest, user, key);
        }
        var replay = transfer(t, key, from, to, 20);
        assertThat(replay.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.getBody().get("id")).isEqualTo(original.getBody().get("id"));
    }

    @Test
    void swappingTwoValidResponsesForIdenticalRequestsCannotReplayTheWrongPosting() {
        String user = uniqueUser("swapped-response");
        String token = token(user);
        UUID from = openAccount(token), to = openAccount(token);
        deposit(from, 100);
        String firstKey = UUID.randomUUID().toString(), secondKey = UUID.randomUUID().toString();
        var first = transfer(token, firstKey, from, to, 20);
        var second = transfer(token, secondKey, from, to, 20);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(first.getBody().get("id")).isNotEqualTo(second.getBody().get("id"));
        double replaysBefore = meters.counter("ledger.idempotency.replays").count();
        double failuresBefore = meters.counter("ledger.idempotency.replay.integrity.failures").count();
        String query = "select response_body from idempotency_keys where principal = ? and idem_key = ?";
        String firstBody = jdbc.queryForObject(query, String.class, user, firstKey);
        String secondBody = jdbc.queryForObject(query, String.class, user, secondKey);
        String secondDigest = jdbc.queryForObject(
                "select response_digest from idempotency_keys where principal = ? and idem_key = ?",
                String.class, user, secondKey);
        String firstDigest = jdbc.queryForObject(
                "select response_digest from idempotency_keys where principal = ? and idem_key = ?",
                String.class, user, firstKey);
        assertThat(firstDigest).hasSize(64).isNotEqualTo(secondDigest);
        String update = "update idempotency_keys set response_body = ?, response_digest = ? where principal = ? and idem_key = ?";
        try {
            jdbc.update(update, secondBody, secondDigest, user, firstKey);
            var failed = transfer(token, firstKey, from, to, 20);
            assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(failed.getBody().get("type"))
                    .isEqualTo("https://ledger.example/problems/idempotency-response-unavailable");
            assertThat(failed.getHeaders().getFirst("Idempotent-Replayed")).isNull();
            assertThat(meters.counter("ledger.idempotency.replays").count()).isEqualTo(replaysBefore);
            assertThat(meters.counter("ledger.idempotency.replay.integrity.failures").count())
                    .isEqualTo(failuresBefore + 1);
            assertThat(balance(from)).isEqualTo(60);
            assertThat(balance(to)).isEqualTo(40);
            assertThat(jdbc.queryForObject("select count(*) from transfers where from_account_id = ?", Long.class, from))
                    .isEqualTo(2L);
        } finally {
            jdbc.update(update, firstBody, firstDigest, user, firstKey);
        }
        assertThat(transfer(token, firstKey, from, to, 20).getBody()).isEqualTo(first.getBody());
    }

    @Test
    void anExistingResponseWithoutADigestRemainsReplayableWithoutBackfilling() {
        String user = uniqueUser("legacy-replay");
        String token = token(user);
        UUID from = openAccount(token), to = openAccount(token);
        deposit(from, 100);
        String key = UUID.randomUUID().toString();
        var first = transfer(token, key, from, to, 20);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        jdbc.update("update idempotency_keys set response_digest = null where principal = ? and idem_key = ?",
                user, key);

        var replay = transfer(token, key, from, to, 20);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(replay.getHeaders().getFirst("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.getBody()).isEqualTo(first.getBody());
        assertThat(jdbc.queryForObject(
                "select response_digest from idempotency_keys where principal = ? and idem_key = ?",
                String.class, user, key)).isNull();
        assertThat(balance(from)).isEqualTo(80);
    }

    @Test
    void legacyReceiptWithAChangedFinancialFieldFailsEvenWithoutDigest() {
        String user = uniqueUser("legacy-amount");
        String token = token(user);
        UUID from = openAccount(token), to = openAccount(token);
        deposit(from, 100);
        String key = UUID.randomUUID().toString();
        var first = transfer(token, key, from, to, 20);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var storedReceipt = jdbc.queryForMap(
                "select response_body, response_digest from idempotency_keys where principal = ? and idem_key = ?",
                user, key);
        try {
            jdbc.update("""
                    update idempotency_keys set response_digest = null,
                        response_body = jsonb_set(response_body::jsonb, '{amount}', '21'::jsonb)::text
                    where principal = ? and idem_key = ?
                    """, user, key);

            var replay = transfer(token, key, from, to, 20);
            assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(replay.getBody().get("type"))
                    .isEqualTo("https://ledger.example/problems/idempotency-response-unavailable");
            assertThat(balance(from)).isEqualTo(80);
            assertThat(balance(to)).isEqualTo(20);
            assertThat(jdbc.queryForObject("select count(*) from transfers where from_account_id = ?", Long.class, from))
                    .isEqualTo(1L);
        } finally {
            jdbc.update("update idempotency_keys set response_body = ?, response_digest = ? where principal = ? and idem_key = ?",
                    storedReceipt.get("response_body"), storedReceipt.get("response_digest"), user, key);
        }
    }

    @Test
    void legacyReceiptReferringToANonexistentPostingCannotBeReplayed() {
        String user = uniqueUser("legacy-id");
        String token = token(user);
        UUID from = openAccount(token), to = openAccount(token);
        deposit(from, 100);
        String key = UUID.randomUUID().toString();
        assertThat(transfer(token, key, from, to, 20).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var storedReceipt = jdbc.queryForMap(
                "select response_body, response_digest from idempotency_keys where principal = ? and idem_key = ?",
                user, key);
        try {
            jdbc.update("""
                    update idempotency_keys set response_digest = null,
                        response_body = jsonb_set(response_body::jsonb, '{id}', to_jsonb(?::text))::text
                    where principal = ? and idem_key = ?
                    """, UUID.randomUUID().toString(), user, key);

            var replay = transfer(token, key, from, to, 20);
            assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(replay.getBody().get("type"))
                    .isEqualTo("https://ledger.example/problems/idempotency-response-unavailable");
            assertThat(balance(from)).isEqualTo(80);
            assertThat(balance(to)).isEqualTo(20);
        } finally {
            jdbc.update("update idempotency_keys set response_body = ?, response_digest = ? where principal = ? and idem_key = ?",
                    storedReceipt.get("response_body"), storedReceipt.get("response_digest"), user, key);
        }
    }

    @Test
    void legacyReceiptCannotSubstituteCurrentSettlementStateForOriginalResponse() {
        String user = uniqueUser("legacy-status");
        String token = token(user);
        UUID from = openAccount(token), to = openAccount(token);
        deposit(from, 100);
        String key = UUID.randomUUID().toString();
        assertThat(transfer(token, key, from, to, 20).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var storedReceipt = jdbc.queryForMap(
                "select response_body, response_digest from idempotency_keys where principal = ? and idem_key = ?",
                user, key);
        try {
            jdbc.update("""
                    update idempotency_keys set response_digest = null,
                        response_body = jsonb_set(response_body::jsonb, '{status}', '"SETTLED"'::jsonb)::text
                    where principal = ? and idem_key = ?
                    """, user, key);
            var replay = transfer(token, key, from, to, 20);
            assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(replay.getBody().get("type"))
                    .isEqualTo("https://ledger.example/problems/idempotency-response-unavailable");
            assertThat(balance(from)).isEqualTo(80);
        } finally {
            jdbc.update("update idempotency_keys set response_body = ?, response_digest = ? where principal = ? and idem_key = ?",
                    storedReceipt.get("response_body"), storedReceipt.get("response_digest"), user, key);
        }
    }

    @Test
    void keysAreScopedPerCaller() {
        String alice = token(uniqueUser("alice")), bob = token(uniqueUser("bob"));
        UUID a1 = openAccount(alice), a2 = openAccount(alice), b1 = openAccount(bob), b2 = openAccount(bob);
        deposit(a1, 500);
        deposit(b1, 500);
        String shared = "same-key";
        assertThat(transfer(alice, shared, a1, a2, 50).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(transfer(bob, shared, b1, b2, 70).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(balance(b1)).isEqualTo(430);
    }

    @Test
    void concurrentDuplicatesExecuteExactlyOnce() throws Exception {
        String t = token(uniqueUser("idem"));
        UUID from = openAccount(t), to = openAccount(t);
        deposit(from, 1_000);
        String key = UUID.randomUUID().toString();

        List<Future<ResponseEntity<Map>>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(20)) {
            for (int i = 0; i < 20; i++) {
                results.add(pool.submit((Callable<ResponseEntity<Map>>) () -> transfer(t, key, from, to, 250)));
            }
        }
        Set<Object> ids = results.stream().map(f -> {
            try {
                var r = f.get();
                assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
                return r.getBody().get("id");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }).collect(Collectors.toSet());

        assertThat(ids).hasSize(1);
        assertThat(balance(from)).isEqualTo(750);
        assertThat(jdbc.queryForObject("select count(*) from transfers where from_account_id = ?", Long.class, from))
                .isEqualTo(1);
    }

    @Test
    void failedRequestReleasesKey() {
        String t = token(uniqueUser("idem"));
        UUID from = openAccount(t), to = openAccount(t);
        String key = UUID.randomUUID().toString();

        assertThat(transfer(t, key, from, to, 100).getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        deposit(from, 100);
        assertThat(transfer(t, key, from, to, 100).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void missingKeyIsBadRequest() {
        String t = token(uniqueUser("idem"));
        UUID from = openAccount(t), to = openAccount(t);
        assertThat(transfer(t, null, from, to, 1).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void onePrincipalCannotReuseADepositKeyForATransfer() {
        String admin = adminToken();
        UUID from = openAccount(admin), to = openAccount(admin);
        String key = UUID.randomUUID().toString();
        var deposit = call(HttpMethod.POST, "/api/accounts/" + from + "/deposits", admin,
                Map.of("amount", 300), key);
        assertThat(deposit.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var rejected = transfer(admin, key, from, to, 100);
        assertThat(rejected.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(rejected.getBody().get("type")).isEqualTo("https://ledger.example/problems/idempotency-key-reused");
        assertThat(balance(from)).isEqualTo(300);
        assertThat(balance(to)).isZero();
    }

    @Test
    void enforcesKeyLengthBeforePostingButAcceptsTheInclusiveBoundary() {
        String token = token(uniqueUser("idem-limit"));
        UUID from = openAccount(token), to = openAccount(token);
        deposit(from, 100);
        String largestKey = "a".repeat(128);

        assertThat(transfer(token, largestKey + "x", from, to, 10).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(balance(from)).isEqualTo(100);
        assertThat(transfer(token, largestKey, from, to, 10).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(transfer(token, largestKey, from, to, 10).getHeaders().getFirst("Idempotent-Replayed"))
                .isEqualTo("true");
        assertThat(balance(from)).isEqualTo(90);
    }
}
