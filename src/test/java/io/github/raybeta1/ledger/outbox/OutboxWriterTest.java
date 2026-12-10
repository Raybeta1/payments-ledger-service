package io.github.raybeta1.ledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OutboxWriterTest {
    private final EntityManager em = mock(EntityManager.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final OutboxWriter writer = new OutboxWriter(em, mapper);

    @Test
    void appendPersistsRoutingMetadataAndTheUnpublishedPayload() throws Exception {
        var aggregateId = UUID.randomUUID();
        var eventId = UUID.randomUUID();
        writer.append("Transfer", aggregateId, "TransferPosted", eventId, Map.of("amount", 250));

        var event = ArgumentCaptor.forClass(OutboxEvent.class);
        verify(em).persist(event.capture());
        var stored = event.getValue();
        assertThat(stored.getId()).isEqualTo(eventId);
        assertThat(stored.getAggregateId()).isEqualTo(aggregateId);
        assertThat(stored.getAggregateType()).isEqualTo("Transfer");
        assertThat(stored.getEventType()).isEqualTo("TransferPosted");
        assertThat(mapper.readTree(stored.getPayload()).get("amount").intValue()).isEqualTo(250);
        assertThat(stored.getPublishedAt()).isNull();
    }

    @Test
    void serializationFailureDoesNotPersistAnything() {
        assertThatThrownBy(() -> writer.append(
                "Transfer", UUID.randomUUID(), "TransferPosted", UUID.randomUUID(), new Object()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasCauseInstanceOf(JsonProcessingException.class);
        verifyNoInteractions(em);
    }
}
