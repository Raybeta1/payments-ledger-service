package io.github.raybeta1.ledger.config;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;
import org.junit.jupiter.api.Test;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;

class OutboxPropertiesTest {
    @ParameterizedTest
    @ValueSource(strings = {".", "..", "has space", "invalid/topic", "posted:bad"})
    void rejectsInvalidKafkaTopicNames(String topic) {
        assertThatThrownBy(() -> new LedgerProperties.Outbox(topic, 10, true))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ledger.outbox.topic");
    }

    @Test
    void leavesRoomForTheFourCharacterDeadLetterSuffix() {
        assertThatCode(() -> new LedgerProperties.Outbox("a".repeat(245), 10, true))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> new LedgerProperties.Outbox("a".repeat(246), 10, true))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ledger.outbox.topic");
    }

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void rejectsBatchesThatCannotMakeProgress(int size) {
        assertThatThrownBy(() -> new LedgerProperties.Outbox("posted", size, true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ledger.outbox.batch-size");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void rejectsMissingDestinationEvenWithRelayDisabled(String topic) {
        assertThatThrownBy(() -> new LedgerProperties.Outbox(topic, 10, false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ledger.outbox.topic");
    }
}
