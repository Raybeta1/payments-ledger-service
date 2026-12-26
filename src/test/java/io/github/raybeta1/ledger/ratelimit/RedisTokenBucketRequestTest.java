package io.github.raybeta1.ledger.ratelimit;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

class RedisTokenBucketRequestTest {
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
