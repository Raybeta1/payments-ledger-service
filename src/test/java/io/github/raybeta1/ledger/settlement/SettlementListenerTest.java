package io.github.raybeta1.ledger.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.raybeta1.ledger.transfer.TransferKind;
import io.github.raybeta1.ledger.transfer.TransferPostedEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import java.time.Instant;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class SettlementListenerTest {
    private final SettlementService settlement = mock(SettlementService.class);
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final SettlementListener listener = new SettlementListener(settlement, mapper, meters);

    @AfterEach
    void closeMeters() {
        meters.close();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"null", "{}", "{"})
    void invalidEnvelopesAreNotRetriedOrSentToTheSettlementService(String payload) {
        assertThatThrownBy(() -> listener.onTransferPosted(record("posted", payload)))
                .isInstanceOf(PermanentSettlementException.class)
                .hasMessageContaining("offset 42");
        assertThatCode(() -> listener.onDeadLetter(record("posted.DLT", payload)))
                .doesNotThrowAnyException();
        verifyNoInteractions(settlement);
        assertThat(meters.get("ledger.settlement.dlt.invalid").counter().count()).isEqualTo(1);
    }

    @Test
    void identifierOnlyEnvelopeCannotBeDispatchedToEitherConsumer() throws Exception {
        var event = new TransferPostedEvent(UUID.randomUUID(), UUID.randomUUID(), null,
                null, null, 0, null, null);
        String payload = mapper.writeValueAsString(event);
        assertThatThrownBy(() -> listener.onTransferPosted(record("posted", payload)))
                .isInstanceOf(PermanentSettlementException.class).hasMessageContaining("invalid posting details");
        assertThatCode(() -> listener.onDeadLetter(record("posted.DLT", payload))).doesNotThrowAnyException();
        verifyNoInteractions(settlement);
        assertThat(meters.get("ledger.settlement.dlt.invalid").counter().count()).isEqualTo(1);
    }

    @Test
    void aWellFormedButOrphanedDeadLetterIsCountedWithoutRetrying() throws Exception {
        var event = new TransferPostedEvent(UUID.randomUUID(), UUID.randomUUID(), TransferKind.TRANSFER,
                UUID.randomUUID(), UUID.randomUUID(), 250, "USD", Instant.EPOCH);
        doThrow(new PermanentSettlementException("unknown transfer")).when(settlement).markFailed(event);
        assertThatCode(() -> listener.onDeadLetter(record("posted.DLT", mapper.writeValueAsString(event))))
                .doesNotThrowAnyException();
        assertThat(meters.get("ledger.settlement.dlt.invalid").counter().count()).isEqualTo(1);
    }

    @Test
    void databaseFailureWhileHandlingDeadLetterPropagatesForRedelivery() throws Exception {
        var event = new TransferPostedEvent(UUID.randomUUID(), UUID.randomUUID(), TransferKind.TRANSFER,
                UUID.randomUUID(), UUID.randomUUID(), 250, "USD", Instant.EPOCH);
        var failure = new org.springframework.dao.DataAccessResourceFailureException("database unavailable");
        doThrow(failure).when(settlement).markFailed(event);
        String payload = mapper.writeValueAsString(event);
        assertThatThrownBy(() -> listener.onDeadLetter(record("posted.DLT", payload))).isSameAs(failure);
        assertThat(meters.get("ledger.settlement.dlt.invalid").counter().count()).isZero();
    }

    @Test
    void validEventsAreDispatchedWithTheirOriginalIdentifiers() throws Exception {
        var event = new TransferPostedEvent(UUID.randomUUID(), UUID.randomUUID(), TransferKind.TRANSFER,
                UUID.randomUUID(), UUID.randomUUID(), 250, "USD", Instant.EPOCH);
        String payload = mapper.writeValueAsString(event);

        listener.onTransferPosted(record("posted", payload));
        listener.onDeadLetter(record("posted.DLT", payload));

        verify(settlement).settle(argThat(received -> received.equals(event)));
        verify(settlement).markFailed(event);
        assertThat(meters.get("ledger.settlement.dlt.invalid").counter().count()).isZero();
    }

    private ConsumerRecord<String, String> record(String topic, String payload) {
        return new ConsumerRecord<>(topic, 0, 42L, "key", payload);
    }
}
