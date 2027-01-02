package io.github.raybeta1.ledger.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.apache.kafka.clients.consumer.Consumer;
import java.time.Duration;
import org.springframework.kafka.listener.ConsumerAwareRecordRecoverer;

class KafkaRecoveryTest {
    @Test
    @SuppressWarnings("unchecked")
    void configuredHandlerRetainsDeadLetterEvenWithZeroSourceRetries() {
        var meters = new SimpleMeterRegistry();
        try {
            var props = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 1, true),
                    new LedgerProperties.Settlement(0, Duration.ofMillis(1), 1, Duration.ofMillis(1)));
            KafkaTemplate<String, String> template = mock(KafkaTemplate.class);
            var handler = new KafkaConfig().kafkaErrorHandler(template, props, meters);
            handler.setSeekAfterError(false);
            var record = new ConsumerRecord<>("posted.DLT", 0, 1L, "key", "value");
            Consumer<String, String> consumer = mock(Consumer.class);
            var container = mock(MessageListenerContainer.class);
            for (int i = 0; i < 3; i++) {
                assertThat(handler.handleOne(new IllegalStateException("database outage"), record,
                        consumer, container)).isFalse();
            }
            assertThat(meters.get("ledger.settlement.dlt.delivery.failures").counter().count()).isEqualTo(3);
            assertThat(meters.get("ledger.settlement.dlt.recovery.failures").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }

    @Test
    void deadLetterFailureIsNotAcknowledgedOrPublishedToAnotherTopic() {
        var publisher = mock(ConsumerAwareRecordRecoverer.class);
        var meters = new SimpleMeterRegistry();
        try {
            var failures = meters.counter("ledger.settlement.dlt.recovery.failures");
            var recoverer = KafkaConfig.retainFailedDeadLetter("posted", publisher, failures,
                    meters.counter("ledger.settlement.dlt.publish.failures"));
            var record = new ConsumerRecord<>("posted.DLT", 0, 42L, "key", "value");
            var cause = new IllegalStateException("database unavailable");
            assertThatThrownBy(() -> recoverer.accept(record, null, cause))
                    .isInstanceOf(IllegalStateException.class).hasCause(cause);
            verifyNoInteractions(publisher);
            assertThat(failures.count()).isEqualTo(1);
            assertThat(meters.get("ledger.settlement.dlt.publish.failures").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }

    @Test
    void sourceDeadLetterPublishFailureIsNotSwallowed() {
        var publisher = mock(ConsumerAwareRecordRecoverer.class);
        var meters = new SimpleMeterRegistry();
        try {
            var failures = meters.counter("ledger.settlement.dlt.recovery.failures");
            var recoverer = KafkaConfig.retainFailedDeadLetter("posted", publisher, failures,
                    meters.counter("ledger.settlement.dlt.publish.failures"));
            var record = new ConsumerRecord<>("posted", 2, 42L, "key", "value");
            var original = new IllegalArgumentException("invalid event");
            var failedPublish = new IllegalStateException("broker unavailable");
            doThrow(failedPublish).when(publisher).accept(record, null, original);
            assertThatThrownBy(() -> recoverer.accept(record, null, original)).isSameAs(failedPublish);
            assertThat(failures.count()).isZero();
            assertThat(meters.get("ledger.settlement.dlt.publish.failures").counter().count()).isEqualTo(1);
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
            var recoverer = KafkaConfig.retainFailedDeadLetter("posted", publisher, failures,
                    meters.counter("ledger.settlement.dlt.publish.failures"));
            var record = new ConsumerRecord<>("posted", 2, 42L, "key", "value");
            var cause = new IllegalArgumentException("invalid event");
            recoverer.accept(record, null, cause);
            verify(publisher).accept(record, null, cause);
            assertThat(failures.count()).isZero();
            assertThat(meters.get("ledger.settlement.dlt.publish.failures").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }
}
