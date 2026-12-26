package io.github.raybeta1.ledger.settlement;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.raybeta1.ledger.transfer.TransferPostedEvent;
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

    private final SettlementService settlement;
    private final ObjectMapper mapper;

    public SettlementListener(SettlementService settlement, ObjectMapper mapper) {
        this.settlement = settlement;
        this.mapper = mapper;
    }

    @KafkaListener(id = LISTENER_ID, groupId = "settlement", topics = "${ledger.outbox.topic}")
    public void onTransferPosted(ConsumerRecord<String, String> record) {
        settlement.settle(parse(record));
    }

    @KafkaListener(id = DLT_LISTENER_ID, groupId = "settlement-dlt", topics = "${ledger.outbox.topic}.DLT")
    public void onDeadLetter(ConsumerRecord<String, String> record) {
        try {
            settlement.markFailed(parse(record));
        } catch (PermanentSettlementException e) {
            // Invalid envelope: leave it in the DLT for inspection without updating a transfer.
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
            throw new PermanentSettlementException("malformed event at offset " + record.offset(), e);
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
        return event;
    }
}
