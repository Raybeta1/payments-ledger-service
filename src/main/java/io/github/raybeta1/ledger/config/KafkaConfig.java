package io.github.raybeta1.ledger.config;

import io.github.raybeta1.ledger.settlement.PermanentSettlementException;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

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
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template, LedgerProperties props) {
        var recoverer = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new TopicPartition(record.topic() + ".DLT", -1));
        var s = props.settlement();
        var backoff = new ExponentialBackOffWithMaxRetries(s.maxRetries());
        backoff.setInitialInterval(s.initialBackoff().toMillis());
        backoff.setMultiplier(s.backoffMultiplier());
        backoff.setMaxInterval(s.maxBackoff().toMillis());
        var handler = new DefaultErrorHandler(recoverer, backoff);
        handler.addNotRetryableExceptions(PermanentSettlementException.class);
        return handler;
    }
}
