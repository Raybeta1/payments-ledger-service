package io.github.raybeta1.ledger.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "ledger")
public record LedgerProperties(
        Security security,
        RateLimit rateLimit,
        Outbox outbox,
        Settlement settlement) {

    /**
     * @param jwtSecret HMAC-SHA256 key, at least 32 bytes
     * @param devTokenEndpoint expose POST /auth/token to mint tokens (local development only)
     */
    public record Security(String jwtSecret, @DefaultValue("false") boolean devTokenEndpoint,
                           @DefaultValue("PT1H") Duration tokenTtl) {
        public Security {
            if (tokenTtl == null || tokenTtl.compareTo(Duration.ofSeconds(1)) < 0) {
                throw new IllegalArgumentException("ledger.security.token-ttl must be at least one second");
            }
        }
    }

    /**
     * Token bucket per authenticated principal.
     * @param failOpen allow requests when Redis is unavailable
     */
    public record RateLimit(@DefaultValue("true") boolean enabled,
                            @DefaultValue("200") int capacity,
                            @DefaultValue("100") double refillPerSecond,
                            @DefaultValue("true") boolean failOpen) {
        public RateLimit {
            if (enabled) {
                validateBucketParameters(capacity, refillPerSecond);
            }
        }

        /** Shared by configuration binding and direct token-bucket callers. */
        public static void validateBucketParameters(int capacity, double refillPerSecond) {
            if (capacity < 1 || !Double.isFinite(refillPerSecond) || refillPerSecond <= 0) {
                throw new IllegalArgumentException("enabled ledger.rate-limit requires positive capacity and refill rate");
            }
            // Redis Lua uses IEEE-754 doubles. Keep refill and expiry delays
            // (including the script's extra second) inside the exact integer range.
            if (Math.ceil(capacity * 1000.0 / refillPerSecond) > 9_007_199_254_739_991.0) {
                throw new IllegalArgumentException("ledger.rate-limit refill delay exceeds Redis integer precision");
            }
        }
    }

    public record Outbox(@DefaultValue("ledger.transfers.posted") String topic,
                         @DefaultValue("200") int batchSize,
                         @DefaultValue("true") boolean relayEnabled) {
        public Outbox {
            // Kafka limits topic names to 249 characters, including our DLT suffix.
            if (topic == null || !topic.matches("[a-zA-Z0-9._-]{1,245}")
                    || ".".equals(topic) || "..".equals(topic)) {
                throw new IllegalArgumentException("ledger.outbox.topic must be a valid Kafka topic with room for .DLT");
            }
            if (batchSize < 1) {
                throw new IllegalArgumentException("ledger.outbox.batch-size must be positive");
            }
        }
    }

    public record Settlement(@DefaultValue("4") int maxRetries,
                             @DefaultValue("PT0.2S") Duration initialBackoff,
                             @DefaultValue("2.0") double backoffMultiplier,
                             @DefaultValue("PT5S") Duration maxBackoff) {
        public Settlement {
            if (maxRetries < 0) {
                throw new IllegalArgumentException("ledger.settlement.max-retries cannot be negative");
            }
            if (initialBackoff == null || maxBackoff == null
                    || initialBackoff.compareTo(Duration.ofMillis(1)) < 0
                    || maxBackoff.compareTo(initialBackoff) < 0) {
                throw new IllegalArgumentException("ledger.settlement backoff requires 1ms <= initial <= maximum");
            }
            if (!Double.isFinite(backoffMultiplier) || backoffMultiplier < 1) {
                throw new IllegalArgumentException("ledger.settlement.backoff-multiplier must be finite and at least 1");
            }
        }
    }
}
