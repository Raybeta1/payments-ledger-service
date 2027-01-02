package io.github.raybeta1.ledger.outbox;

import io.github.raybeta1.ledger.config.LedgerProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes outbox rows to Kafka, then marks them published in the same
 * database transaction that claimed them.
 *
 * <p>If the process dies after Kafka acknowledged a record but before the
 * database commit, the row stays unpublished and is sent again: delivery is
 * at-least-once, and consumers deduplicate using the event ID in the payload.
 * A relay crash cannot remove the durable outbox row.
 */
@Component
@ConditionalOnProperty(prefix = "ledger.outbox", name = "relay-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

    public static final String EVENT_ID_HEADER = "event-id";
    public static final String EVENT_TYPE_HEADER = "event-type";
    static final int MAX_BATCHES_PER_POLL = 10;
    private static final long SEND_ADMISSION_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final long ACK_WAIT_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxRepository outbox;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;
    private final LedgerProperties.Outbox props;
    private final Counter published;
    private final Counter failedPolls;
    private final LongSupplier ticker;

    @Autowired
    public OutboxRelay(OutboxRepository outbox, KafkaTemplate<String, String> kafka, TransactionTemplate tx,
                       LedgerProperties props, MeterRegistry meters) {
        this(outbox, kafka, tx, props, meters, System::nanoTime);
    }

    OutboxRelay(OutboxRepository outbox, KafkaTemplate<String, String> kafka, TransactionTemplate tx,
                LedgerProperties props, MeterRegistry meters, LongSupplier ticker) {
        this.ticker = ticker;
        this.outbox = outbox;
        this.kafka = kafka;
        this.tx = tx;
        this.props = props.outbox();
        this.published = Counter.builder("ledger.outbox.published").register(meters);
        this.failedPolls = Counter.builder("ledger.outbox.poll.failures").register(meters);
        Gauge.builder("ledger.outbox.pending", outbox, OutboxRepository::countByPublishedAtIsNull).register(meters);
        Gauge.builder("ledger.outbox.oldest.pending.age", outbox, OutboxRepository::oldestPendingAgeSeconds)
                .baseUnit("seconds")
                .description("Age of the oldest unpublished outbox event, or zero if none")
                .register(meters);
    }

    @Scheduled(fixedDelayString = "${ledger.outbox.poll-interval-ms:100}")
    public void poll() {
        try {
            // Yield to the scheduler even when rows arrive as fast as we publish.
            for (int i = 0; i < MAX_BATCHES_PER_POLL && !Thread.currentThread().isInterrupted(); i++) {
                if (relayBatch() < props.batchSize()) {
                    return;
                }
            }
        } catch (RuntimeException e) {
            failedPolls.increment();
            log.warn("outbox relay failed, will retry ({}); inspect broker and database health",
                    e.getClass().getSimpleName());
        }
    }

    /** Publishes one batch; returns how many events were published. */
    public int relayBatch() {
        Integer n = tx.execute(status -> {
            List<OutboxEvent> batch = outbox.claimBatch(props.batchSize());
            List<CompletableFuture<SendResult<String, String>>> sends = new ArrayList<>(batch.size());
            long sendStarted = ticker.getAsLong();
            for (OutboxEvent e : batch) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new IllegalStateException("interrupted before kafka publish",
                            new InterruptedException());
                }
                if (ticker.getAsLong() - sendStarted >= SEND_ADMISSION_NANOS) {
                    throw new IllegalStateException("kafka send admission budget exhausted");
                }
                ProducerRecord<String, String> rec =
                        new ProducerRecord<>(props.topic(), e.getAggregateId().toString(), e.getPayload());
                rec.headers().add(EVENT_ID_HEADER, e.getId().toString().getBytes(StandardCharsets.UTF_8));
                rec.headers().add(EVENT_TYPE_HEADER, e.getEventType().getBytes(StandardCharsets.UTF_8));
                sends.add(kafka.send(rec));
            }
            // A single monotonic budget bounds waiting for all acknowledgements, not each send.
            long waitStarted = ticker.getAsLong();
            for (CompletableFuture<SendResult<String, String>> f : sends) {
                try {
                    long remaining = Math.max(0, ACK_WAIT_NANOS - (ticker.getAsLong() - waitStarted));
                    f.get(remaining, TimeUnit.NANOSECONDS); // acks=all: durable in Kafka before we mark it
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("interrupted while waiting for kafka publish", ex);
                } catch (ExecutionException | TimeoutException ex) {
                    throw new IllegalStateException("kafka publish failed", ex);
                }
            }
            if (Thread.currentThread().isInterrupted()) {
                throw new IllegalStateException("interrupted before recording kafka publication",
                        new InterruptedException());
            }
            Instant now = Instant.now();
            batch.forEach(e -> e.markPublished(now));
            return batch.size();
        });
        int count = n == null ? 0 : n;
        published.increment(count);
        return count;
    }
}
