package io.github.raybeta1.ledger.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Appends events to the outbox inside the caller's transaction. */
@Component
public class OutboxWriter {

    private final EntityManager em;
    private final ObjectMapper mapper;

    public OutboxWriter(EntityManager em, ObjectMapper mapper) {
        this.em = em;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(String aggregateType, UUID aggregateId, String eventType, UUID eventId, Object event) {
        try {
            em.persist(new OutboxEvent(eventId, aggregateType, aggregateId, eventType, mapper.writeValueAsString(event)));
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("cannot serialize event", e);
        }
    }
}
