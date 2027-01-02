package io.github.raybeta1.ledger.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import io.github.raybeta1.ledger.transfer.TransferPostedEvent;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Read-only validation of retained payloads against their own transfer rows. */
@Component
public class OutboxPayloadAudit {
    private final JdbcTemplate jdbc;
    private final ObjectReader reader;

    public OutboxPayloadAudit(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.reader = mapper.readerFor(TransferPostedEvent.class)
                .with(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
                .with(DeserializationFeature.FAIL_ON_NULL_CREATOR_PROPERTIES)
                .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES);
    }

    /** Invoke inside the audit's read-only repeatable-read transaction. */
    public long countMismatches() {
        return jdbc.query(connection -> {
            var statement = connection.prepareStatement("""
                    select e.id as event_id, e.payload, t.id as transfer_id, t.kind,
                           t.from_account_id, t.to_account_id, t.amount, t.currency, t.created_at
                    from outbox_events e
                    join transfers t on t.id = e.aggregate_id
                    where e.aggregate_type = 'Transfer' and e.event_type = 'TransferPosted'
                    """);
            statement.setFetchSize(256);
            return statement;
        }, rs -> {
            long mismatches = 0;
            while (rs.next()) {
                if (!matches(rs)) {
                    mismatches++;
                }
            }
            return mismatches;
        });
    }

    private boolean matches(ResultSet row) throws SQLException {
        TransferPostedEvent event;
        try {
            event = reader.readValue(row.getString("payload"));
        } catch (JsonProcessingException e) {
            // Never echo a persisted financial payload or its parser exception.
            return false;
        }
        // The posting and envelope originate from the same instant. PostgreSQL
        // stores microseconds; do not report sub-microsecond rounding as corruption.
        return event != null
                && row.getObject("event_id", UUID.class).equals(event.eventId())
                && row.getObject("transfer_id", UUID.class).equals(event.transferId())
                && event.kind() != null && row.getString("kind").equals(event.kind().name())
                && row.getObject("from_account_id", UUID.class).equals(event.fromAccountId())
                && row.getObject("to_account_id", UUID.class).equals(event.toAccountId())
                && row.getLong("amount") == event.amount()
                && row.getString("currency").equals(event.currency())
                && event.occurredAt() != null
                && Duration.between(row.getObject("created_at", OffsetDateTime.class).toInstant(),
                        event.occurredAt()).abs().compareTo(Duration.ofNanos(1_000)) < 0;
    }
}
