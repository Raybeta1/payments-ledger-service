package io.github.raybeta1.ledger.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SecurityPropertiesTest {
    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void rejectsTokensThatExpireBeforeTheyCanBeUsed(long seconds) {
        assertThatThrownBy(() -> new LedgerProperties.Security("test-key", false, Duration.ofSeconds(seconds)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ledger.security.token-ttl");
    }
}
