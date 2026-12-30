package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.raybeta1.ledger.ratelimit.RedisTokenBucket;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;

class RedisTokenBucketTest extends IntegrationTest {

    @Autowired RedisTokenBucket bucket;
    @Autowired StringRedisTemplate redis;

    @Test
    void allowsBurstThenRefills() throws Exception {
        String key = UUID.randomUUID().toString();
        for (int i = 0; i < 5; i++) {
            assertThat(bucket.tryConsume(key, 5, 2.0, 1).allowed()).isTrue();
        }
        var denied = bucket.tryConsume(key, 5, 2.0, 1);
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.retryAfterMillis()).isBetween(1L, 500L);

        Thread.sleep(600); // 2 tokens/s -> at least one token back
        assertThat(bucket.tryConsume(key, 5, 2.0, 1).allowed()).isTrue();
    }

    @Test
    void backwardsClockJumpCannotRecreditElapsedTime() {
        String key = UUID.randomUUID().toString();
        String redisKey = "ratelimit:" + key;
        long future = System.currentTimeMillis() + 3_600_000;
        try {
            redis.opsForHash().put(redisKey, "tokens", "0");
            redis.opsForHash().put(redisKey, "ts", Long.toString(future));
            var denied = bucket.tryConsume(key, 10, 1, 1);
            assertThat(denied.allowed()).isFalse();
            assertThat(denied.retryAfterMillis()).isGreaterThan(3_500_000L);
            assertThat(redis.getExpire(redisKey, TimeUnit.MILLISECONDS)).isGreaterThan(3_500_000L);
            assertThat(redis.opsForHash().get(redisKey, "ts")).isEqualTo(Long.toString(future));
            assertThat(bucket.tryConsume(key, 10, 1, 1).remaining()).isZero();
        } finally {
            redis.delete(redisKey);
        }
    }

    @Test
    void partiallyStoredBucketDoesNotRefillAsACompletelyNewBucket() {
        String key = UUID.randomUUID().toString();
        String redisKey = "ratelimit:" + key;
        try {
            redis.opsForHash().put(redisKey, "ts", Long.toString(System.currentTimeMillis()));
            var stored = redis.opsForHash().entries(redisKey);
            assertThatThrownBy(() -> bucket.tryConsume(key, 10, 1, 1))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
            assertThat(redis.opsForHash().entries(redisKey)).isEqualTo(stored);
        } finally {
            redis.delete(redisKey);
        }
    }

    @Test
    void malformedBucketValuesAreNeverOverwrittenByAConsumptionAttempt() {
        String key = UUID.randomUUID().toString();
        String redisKey = "ratelimit:" + key;
        try {
            String now = Long.toString(System.currentTimeMillis());
            var corrupt = java.util.List.of(
                    java.util.Map.of("tokens", "not-a-number", "ts", now),
                    java.util.Map.of("tokens", "-2", "ts", now),
                    java.util.Map.of("tokens", "1", "ts", "invalid"),
                    java.util.Map.of("tokens", "1", "ts", "1.5"),
                    java.util.Map.of("unexpected", "data"));
            for (var state : corrupt) {
                redis.delete(redisKey);
                redis.opsForHash().putAll(redisKey, state);
                var stored = redis.opsForHash().entries(redisKey);
                assertThatThrownBy(() -> bucket.tryConsume(key, 10, 1, 1))
                        .isInstanceOf(org.springframework.dao.DataAccessException.class);
                assertThat(redis.opsForHash().entries(redisKey)).isEqualTo(stored);
            }
        } finally {
            redis.delete(redisKey);
        }
    }

    @Test
    void repeatedReadsCannotRoundAnAlmostWholeTokenUpToSpendableCredit() {
        String key = UUID.randomUUID().toString();
        String redisKey = "ratelimit:" + key;
        try {
            // Keep the refill timestamp in the future to isolate serialization
            // from actual elapsed time and exercise the same stored fraction twice.
            redis.opsForHash().put(redisKey, "tokens", "0.9999999999999999");
            redis.opsForHash().put(redisKey, "ts", Long.toString(System.currentTimeMillis() + 60_000));
            for (int i = 0; i < 2; i++) {
                var denied = bucket.tryConsume(key, 10, 1, 1);
                assertThat(denied.allowed()).isFalse();
                assertThat(denied.remaining()).isZero();
            }
            assertThat(Double.parseDouble((String) redis.opsForHash().get(redisKey, "tokens")))
                    .isLessThan(1.0);
        } finally {
            redis.delete(redisKey);
        }
    }

    @Test
    void aCorruptPrincipalBucketUsesTheConfiguredFailOpenPolicyWithoutAFalseAllowanceHeader() {
        String principal = uniqueUser("corrupt-bucket");
        String redisKey = "ratelimit:user:" + principal;
        try {
            redis.opsForHash().put(redisKey, "ts", Long.toString(System.currentTimeMillis()));
            var stored = redis.opsForHash().entries(redisKey);
            var response = http.exchange("/api/accounts", org.springframework.http.HttpMethod.GET,
                    new org.springframework.http.HttpEntity<>(headers(token(principal))), String.class);
            assertThat(response.getStatusCode()).isEqualTo(org.springframework.http.HttpStatus.OK);
            assertThat(response.getHeaders().getFirst("X-RateLimit-Remaining")).isNull();
            assertThat(response.getHeaders().getFirst("Retry-After")).isNull();
            assertThat(redis.opsForHash().entries(redisKey)).isEqualTo(stored);
        } finally {
            redis.delete(redisKey);
        }
    }

    @Test
    void concurrentCallersCannotOverdrawBucket() throws Exception {
        String key = UUID.randomUUID().toString();
        AtomicInteger allowed = new AtomicInteger();
        try (ExecutorService pool = Executors.newFixedThreadPool(32)) {
            for (int i = 0; i < 200; i++) {
                pool.submit(() -> {
                    if (bucket.tryConsume(key, 20, 0.001, 1).allowed()) {
                        allowed.incrementAndGet();
                    }
                });
            }
        }
        assertThat(allowed.get()).isEqualTo(20);
    }
}
