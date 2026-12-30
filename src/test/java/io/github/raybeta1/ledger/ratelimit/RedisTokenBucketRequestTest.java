package io.github.raybeta1.ledger.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.List;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class RedisTokenBucketRequestTest {
    @Test
    void directCallCannotSendInvalidRefillParametersToRedis() {
        var redis = mock(StringRedisTemplate.class);
        var bucket = new RedisTokenBucket(redis);
        for (double rate : new double[] {0, -1, Double.NaN, Double.POSITIVE_INFINITY, Double.MIN_VALUE}) {
            assertThatThrownBy(() -> bucket.tryConsume("test", 10, rate, 1))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> bucket.tryConsume("test", 0, 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(redis);
    }

    @Test
    void malformedRedisRepliesCannotBecomeFalseRateLimitDecisions() {
        for (List<?> reply : java.util.Arrays.<List<?>>asList(null, List.of(), List.of(1L, 0L),
                List.of(2L, 0L, 1L), List.of(0L, -1L, 0L), List.of(0L, 0L, 0L),
                List.of(1L, 1L, 0L), List.of(1L, 0L, 11L), List.of(1L, 0L, -1L),
                List.of(0L, Long.MAX_VALUE, 0L), List.of("1", 0L, 1L))) {
            assertThatThrownBy(() -> RedisTokenBucket.parseDecision(reply, 10))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("invalid rate limiter decision");
        }
        assertThat(RedisTokenBucket.parseDecision(List.of(1L, 0L, 9L), 10))
                .isEqualTo(new RedisTokenBucket.Decision(true, 0, 9));
        assertThat(RedisTokenBucket.parseDecision(List.of(0L, 1001L, 0L), 10))
                .isEqualTo(new RedisTokenBucket.Decision(false, 1001, 0));
    }

    @Test
    void invalidConsumptionDoesNotMutateRedisOrCreditTokens() {
        var redis = mock(StringRedisTemplate.class);
        var bucket = new RedisTokenBucket(redis);
        for (int requested : new int[] {Integer.MIN_VALUE, -1, 0, 11}) {
            assertThatThrownBy(() -> bucket.tryConsume("test", 10, 1, requested))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        verifyNoInteractions(redis);
    }
}
