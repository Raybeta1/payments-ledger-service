package io.github.raybeta1.ledger.ratelimit;

import io.github.raybeta1.ledger.config.LedgerProperties;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Distributed token bucket. The refill-and-take step runs as one Lua script,
 * so concurrent requests from any number of app instances cannot overdraw a
 * bucket.
 */
@Component
public class RedisTokenBucket {

    public record Decision(boolean allowed, long retryAfterMillis, long remaining) {}

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SCRIPT =
            RedisScript.of(new ClassPathResource("scripts/token_bucket.lua"), List.class);

    private final StringRedisTemplate redis;

    public RedisTokenBucket(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public Decision tryConsume(String bucket, int capacity, double refillPerSecond, int tokens) {
        LedgerProperties.RateLimit.validateBucketParameters(capacity, refillPerSecond);
        if (tokens < 1 || tokens > capacity) {
            throw new IllegalArgumentException("requested tokens must be between 1 and bucket capacity");
        }
        @SuppressWarnings("unchecked")
        List<Long> r = redis.execute(SCRIPT, List.of("ratelimit:" + bucket),
                String.valueOf(capacity), String.valueOf(refillPerSecond), String.valueOf(tokens));
        return new Decision(r.get(0) == 1L, r.get(1), r.get(2));
    }
}
