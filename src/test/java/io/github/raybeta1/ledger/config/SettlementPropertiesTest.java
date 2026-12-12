package io.github.raybeta1.ledger.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class SettlementPropertiesTest {
    private static final Duration INITIAL = Duration.ofMillis(100);
    private static final Duration MAX = Duration.ofSeconds(2);

    @Test
    void rejectsInvalidRetrySchedulesBeforeCreatingKafkaListeners() {
        assertThatThrownBy(() -> new LedgerProperties.Settlement(-1, INITIAL, 2, MAX))
                .hasMessageContaining("max-retries");
        assertThatThrownBy(() -> new LedgerProperties.Settlement(3, Duration.ofNanos(1), 2, MAX))
                .hasMessageContaining("initial");
        assertThatThrownBy(() -> new LedgerProperties.Settlement(3, MAX, 2, INITIAL))
                .hasMessageContaining("maximum");
        assertThatThrownBy(() -> new LedgerProperties.Settlement(3, INITIAL, Double.NaN, MAX))
                .hasMessageContaining("backoff-multiplier");
    }
}
