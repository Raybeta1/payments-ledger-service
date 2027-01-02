package io.github.raybeta1.ledger.settlement;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.raybeta1.ledger.transfer.TransferPostedEvent;
import io.github.raybeta1.ledger.outbox.OutboxRelay;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Consumes TransferPosted events. Offsets are committed only after a record
 * is processed (ack-mode RECORD), so a consumer killed mid-batch resumes from
 * the first unprocessed record; anything processed but not yet committed is
 * redelivered and skipped by the processed_events check. Failures are retried
 * with exponential backoff and then sent to the dead-letter topic (see
 * KafkaConfig).
 */
@Component
public class SettlementListener {

    public static final String LISTENER_ID = "settlement";
    public static final String DLT_LISTENER_ID = "settlement-dlt";

    private static final Logger log = LoggerFactory.getLogger(SettlementListener.class);
    private final Counter invalidDeadLetters;
    private final Counter invalidSourceRecords;
    private final SettlementService settlement;
    private final ObjectMapper mapper;

    public SettlementListener(SettlementService settlement, ObjectMapper mapper, MeterRegistry meters) {
        this.settlement = settlement;
        this.mapper = mapper;
        this.invalidDeadLetters = Counter.builder("ledger.settlement.dlt.invalid").register(meters);
        this.invalidSourceRecords = Counter.builder("ledger.settlement.source.invalid").register(meters);
    }

    @KafkaListener(id = LISTENER_ID, groupId = "settlement", topics = "${ledger.outbox.topic}")
    public void onTransferPosted(ConsumerRecord<String, String> record) {
        TransferPostedEvent event;
        try {
            event = parse(record);
        } catch (PermanentSettlementException e) {
            invalidSourceRecords.increment();
            throw e;
        }
        settlement.settle(event);
    }

    @KafkaListener(id = DLT_LISTENER_ID, groupId = "settlement-dlt", topics = "${ledger.outbox.topic}.DLT")
    public void onDeadLetter(ConsumerRecord<String, String> record) {
        try {
            settlement.markFailed(parse(record));
        } catch (PermanentSettlementException e) {
            // Leave the durable DLT record for inspection without logging its payload.
            invalidDeadLetters.increment();
            log.warn("invalid settlement DLT record at {}-{} offset {}", record.topic(), record.partition(),
                    record.offset());
        }
    }

    private TransferPostedEvent parse(ConsumerRecord<String, String> record) {
        if (record.value() == null) {
            throw new PermanentSettlementException("missing event payload at offset " + record.offset());
        }

        TransferPostedEvent event;
        try {
            event = mapper.readValue(record.value(), TransferPostedEvent.class);
        } catch (JsonProcessingException e) {
            // Kafka error handling can copy exception details into logs and DLT headers.
            // Parser errors may contain the original financial data.
            throw new PermanentSettlementException("malformed event at offset " + record.offset());
        }

        if (event == null || event.eventId() == null || event.transferId() == null) {
            throw new PermanentSettlementException("missing event or transfer identifier at offset " + record.offset());
        }
        if (event.kind() == null || event.fromAccountId() == null || event.toAccountId() == null
                || event.fromAccountId().equals(event.toAccountId()) || event.amount() <= 0
                || event.currency() == null || !event.currency().matches("[A-Z]{3}")
                || event.occurredAt() == null) {
            throw new PermanentSettlementException("invalid posting details at offset " + record.offset());
        }
        if (!event.transferId().toString().equals(record.key())) {
            throw new PermanentSettlementException("transfer key mismatch at offset " + record.offset());
        }
        requireHeader(record, OutboxRelay.EVENT_ID_HEADER, event.eventId().toString());
        requireHeader(record, OutboxRelay.EVENT_TYPE_HEADER, TransferPostedEvent.TYPE);
        return event;
    }

    /** Legacy or manually replayed records may omit metadata; supplied metadata must be unambiguous. */
    private static void requireHeader(ConsumerRecord<String, String> record, String name, String expected) {
        var headers = record.headers().headers(name).iterator();
        if (!headers.hasNext()) {
            return;
        }
        if (!Arrays.equals(headers.next().value(), expected.getBytes(StandardCharsets.UTF_8))
                || headers.hasNext()) {
            throw new PermanentSettlementException("invalid " + name + " header at offset " + record.offset());
        }
    }
}
