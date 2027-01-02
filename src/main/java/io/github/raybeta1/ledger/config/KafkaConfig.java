package io.github.raybeta1.ledger.config;

import io.github.raybeta1.ledger.settlement.PermanentSettlementException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.kafka.listener.ConsumerAwareRecordRecoverer;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.util.backoff.FixedBackOff;

@Configuration(proxyBeanMethods = false)
public class KafkaConfig {

    @Bean
    NewTopic transfersPostedTopic(LedgerProperties props) {
        return TopicBuilder.name(props.outbox().topic()).partitions(6).replicas(1).build();
    }

    @Bean
    NewTopic transfersPostedDlt(LedgerProperties props) {
        return TopicBuilder.name(props.outbox().topic() + ".DLT").partitions(1).replicas(1).build();
    }

    /**
     * Retries a failing record with exponential backoff, then publishes it to
     * {topic}.DLT. Permanent failures skip the retries.
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template, LedgerProperties props,
                                          MeterRegistry meters) {
        var publisher = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new TopicPartition(props.outbox().topic() + ".DLT", -1));
        var recoverer = retainFailedDeadLetter(props.outbox().topic(), publisher,
                Counter.builder("ledger.settlement.dlt.recovery.failures").register(meters),
                Counter.builder("ledger.settlement.dlt.publish.failures").register(meters));
        var s = props.settlement();
        var backoff = new ExponentialBackOffWithMaxRetries(s.maxRetries());
        backoff.setInitialInterval(s.initialBackoff().toMillis());
        backoff.setMultiplier(s.backoffMultiplier());
        backoff.setMaxInterval(s.maxBackoff().toMillis());
        var handler = new DefaultErrorHandler(recoverer, backoff);
        handler.addNotRetryableExceptions(PermanentSettlementException.class);
        String dlt = props.outbox().topic() + ".DLT";
        // Applying the source retry limit to DLT processing can exhaust retries
        // during a prolonged outage. Retain and pace this independent retry loop.
        handler.setBackOffFunction((record, ex) -> dlt.equals(record.topic())
                ? new FixedBackOff(s.maxBackoff().toMillis(), FixedBackOff.UNLIMITED_ATTEMPTS) : null);
        var dltAttempts = Counter.builder("ledger.settlement.dlt.delivery.failures").register(meters);
        handler.setRetryListeners((record, ex, attempt) -> {
            if (dlt.equals(record.topic())) {
                dltAttempts.increment();
            }
        });
        return handler;
    }

    static ConsumerAwareRecordRecoverer retainFailedDeadLetter(String sourceTopic,
            ConsumerAwareRecordRecoverer publisher, Counter failures, Counter publishFailures) {
        return (record, consumer, ex) -> {
            if (!sourceTopic.equals(record.topic())) {
                // A DLT processing failure (for example a database outage) must remain
                // at its original offset. Throwing makes the error handler seek/retry;
                // publishing to DLT.DLT would silently strand the pending transfer.
                failures.increment();
                throw new IllegalStateException("dead-letter recovery must retry the original offset", ex);
            }
            try {
                publisher.accept(record, consumer, ex);
            } catch (RuntimeException failure) {
                publishFailures.increment();
                throw failure;
            }
        };
    }
}
