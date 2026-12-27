package io.github.raybeta1.ledger.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.raybeta1.ledger.config.LedgerProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SecurityKeyTest {
    @ParameterizedTest
    @ValueSource(strings = {"change-me-change-me-change-me-change-me", "local-dev-secret-local-dev-secret-0123"})
    void documentedDemoKeysAreRejectedWhenDevelopmentModeIsOff(String key) {
        assertThatThrownBy(() -> SecurityConfig.key(props(key, false)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("demo key");
        assertThat(SecurityConfig.key(props(key, true)).getEncoded()).hasSizeGreaterThanOrEqualTo(32);
    }

    @Test
    void missingBlankAndShortKeysFailBeforeCreatingTheDecoder() {
        for (String key : new String[] {null, "", " ", "too-short"}) {
            assertThatThrownBy(() -> SecurityConfig.key(props(key, false)))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("jwt-secret");
        }
    }

    private LedgerProperties props(String key, boolean dev) {
        return new LedgerProperties(new LedgerProperties.Security(key, dev, Duration.ofHours(1)), null, null, null);
    }
}
