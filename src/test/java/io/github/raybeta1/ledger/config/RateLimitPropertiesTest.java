package io.github.raybeta1.ledger.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RateLimitPropertiesTest {
    @ParameterizedTest
    @ValueSource(doubles = {0, -1, Double.NaN, Double.POSITIVE_INFINITY})
    void enabledRateLimiterRequiresAFinitePositiveRefillRate(double rate) {
        assertThatThrownBy(() -> new LedgerProperties.RateLimit(true, 20, rate, true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ledger.rate-limit");
    }

    @Test
    void rejectsARefillDurationThatRedisCannotRepresentExactly() {
        assertThatThrownBy(() -> new LedgerProperties.RateLimit(true, 20, Double.MIN_VALUE, true))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("refill delay");
        assertThatCode(() -> new LedgerProperties.RateLimit(true, 20, 0.001, true)).doesNotThrowAnyException();
    }

    @Test
    void rejectsAnEmptyEnabledBucketButIgnoresDisabledBucketSettings() {
        assertThatThrownBy(() -> new LedgerProperties.RateLimit(true, 0, 2, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> new LedgerProperties.RateLimit(false, 0, 0, false)).doesNotThrowAnyException();
    }
}
