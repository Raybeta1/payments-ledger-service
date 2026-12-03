package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.ratelimit.RedisTokenBucket;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class RedisTokenBucketTest extends IntegrationTest {

    @Autowired RedisTokenBucket bucket;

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
