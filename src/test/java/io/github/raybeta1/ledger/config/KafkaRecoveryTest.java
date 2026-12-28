package io.github.raybeta1.ledger.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.listener.ConsumerAwareRecordRecoverer;

class KafkaRecoveryTest {
    @Test
    void deadLetterFailureIsNotAcknowledgedOrPublishedToAnotherTopic() {
        var publisher = mock(ConsumerAwareRecordRecoverer.class);
        var meters = new SimpleMeterRegistry();
        try {
            var failures = meters.counter("ledger.settlement.dlt.recovery.failures");
            var recoverer = KafkaConfig.retainFailedDeadLetter("posted", publisher, failures);
            var record = new ConsumerRecord<>("posted.DLT", 0, 42L, "key", "value");
            var cause = new IllegalStateException("database unavailable");
            assertThatThrownBy(() -> recoverer.accept(record, null, cause))
                    .isInstanceOf(IllegalStateException.class).hasCause(cause);
            verifyNoInteractions(publisher);
            assertThat(failures.count()).isEqualTo(1);
        } finally {
            meters.close();
        }
    }

    @Test
    void sourceFailureStillDelegatesToTheDurableDeadLetterPublisher() {
        var publisher = mock(ConsumerAwareRecordRecoverer.class);
        var meters = new SimpleMeterRegistry();
        try {
            var failures = meters.counter("ledger.settlement.dlt.recovery.failures");
            var recoverer = KafkaConfig.retainFailedDeadLetter("posted", publisher, failures);
            var record = new ConsumerRecord<>("posted", 2, 42L, "key", "value");
            var cause = new IllegalArgumentException("invalid event");
            recoverer.accept(record, null, cause);
            verify(publisher).accept(record, null, cause);
            assertThat(failures.count()).isZero();
        } finally {
            meters.close();
        }
    }
}
