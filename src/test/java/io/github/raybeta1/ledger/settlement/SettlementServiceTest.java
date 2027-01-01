package io.github.raybeta1.ledger.settlement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.raybeta1.ledger.transfer.Transfer;
import io.github.raybeta1.ledger.transfer.TransferKind;
import io.github.raybeta1.ledger.transfer.TransferPostedEvent;
import io.github.raybeta1.ledger.transfer.TransferRepository;
import io.github.raybeta1.ledger.transfer.TransferStatus;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class SettlementServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TransferRepository transfers = mock(TransferRepository.class);
    private final SettlementRepository records = mock(SettlementRepository.class);
    private final SettlementGateway gateway = mock(SettlementGateway.class);
    private final Transfer transfer = new Transfer(UUID.randomUUID(), TransferKind.TRANSFER,
            UUID.randomUUID(), UUID.randomUUID(), 250, "USD", Instant.EPOCH);

    @Test
    void corruptedPostingFieldsCannotReachTheExternalGateway() {
        var meters = new SimpleMeterRegistry();
        try {
            var service = new SettlementService(jdbc, transfers, records, gateway, meters);
            when(transfers.findByIdForUpdate(transfer.getId())).thenReturn(Optional.of(transfer));
            var events = List.of(
                    event(TransferKind.DEPOSIT, transfer.getFromAccountId(), transfer.getToAccountId(), 250, "USD"),
                    event(TransferKind.TRANSFER, UUID.randomUUID(), transfer.getToAccountId(), 250, "USD"),
                    event(TransferKind.TRANSFER, transfer.getFromAccountId(), UUID.randomUUID(), 250, "USD"),
                    event(TransferKind.TRANSFER, transfer.getFromAccountId(), transfer.getToAccountId(), 251, "USD"),
                    event(TransferKind.TRANSFER, transfer.getFromAccountId(), transfer.getToAccountId(), 250, "EUR"));
            for (var event : events) {
                when(jdbc.update(anyString(), eq(SettlementService.CONSUMER), eq(event.eventId()))).thenReturn(1);
                assertThatThrownBy(() -> service.settle(event)).isInstanceOf(PermanentSettlementException.class)
                        .hasMessageContaining("does not match");
            }
            verifyNoInteractions(records, gateway);
        } finally {
            meters.close();
        }
    }

    @Test
    void unusableGatewayReferenceCannotMarkTransferSettled() {
        var meters = new SimpleMeterRegistry();
        try {
            var service = new SettlementService(jdbc, transfers, records, gateway, meters);
            var event = event(TransferKind.TRANSFER, transfer.getFromAccountId(), transfer.getToAccountId(), 250, "USD");
            when(jdbc.update(anyString(), eq(SettlementService.CONSUMER), eq(event.eventId()))).thenReturn(1);
            when(transfers.findByIdForUpdate(transfer.getId())).thenReturn(Optional.of(transfer));
            when(records.findByTransferId(transfer.getId())).thenReturn(Optional.empty());
            for (String bad : java.util.Arrays.asList(null, " ", "x".repeat(65), "a" + (char) 0)) {
                when(gateway.settle(event)).thenReturn(bad);
                assertThatThrownBy(() -> service.settle(event)).isInstanceOf(TransientSettlementException.class)
                        .hasMessageContaining("unusable settlement reference");
                assertThat(transfer.getStatus()).isEqualTo(TransferStatus.POSTED);
            }
            assertThat(meters.get("ledger.settlement.settled").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }

    @Test
    void mismatchedDeadLetterCannotMarkAnOtherwiseHealthyTransferFailed() {
        var meters = new SimpleMeterRegistry();
        try {
            var service = new SettlementService(jdbc, transfers, records, gateway, meters);
            when(transfers.findByIdForUpdate(transfer.getId())).thenReturn(Optional.of(transfer));
            var corrupt = event(TransferKind.TRANSFER, transfer.getFromAccountId(), transfer.getToAccountId(), 1, "USD");
            assertThatThrownBy(() -> service.markFailed(corrupt)).isInstanceOf(PermanentSettlementException.class);
            assertThat(transfer.getStatus()).isEqualTo(TransferStatus.POSTED);
            verifyNoInteractions(records, gateway, jdbc);
        } finally {
            meters.close();
        }
    }

    @Test
    void orphanedDeadLetterIsAnInvalidRecordNotASuccessfulTransition() {
        var meters = new SimpleMeterRegistry();
        try {
            var service = new SettlementService(jdbc, transfers, records, gateway, meters);
            var event = event(TransferKind.TRANSFER, transfer.getFromAccountId(), transfer.getToAccountId(), 250, "USD");
            when(transfers.findByIdForUpdate(transfer.getId())).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.markFailed(event)).isInstanceOf(PermanentSettlementException.class)
                    .hasMessageContaining("unknown transfer");
            verifyNoInteractions(jdbc, records, gateway);
        } finally {
            meters.close();
        }
    }

    @Test
    void pendingTransferWithExistingSettlementIsNotSilentlyAcknowledgedOrFailed() {
        var meters = new SimpleMeterRegistry();
        try {
            var service = new SettlementService(jdbc, transfers, records, gateway, meters);
            var event = event(TransferKind.TRANSFER, transfer.getFromAccountId(), transfer.getToAccountId(), 250, "USD");
            when(jdbc.update(anyString(), eq(SettlementService.CONSUMER), eq(event.eventId()))).thenReturn(1);
            when(transfers.findByIdForUpdate(transfer.getId())).thenReturn(Optional.of(transfer));
            when(records.findByTransferId(transfer.getId())).thenReturn(Optional.of(
                    new Settlement(UUID.randomUUID(), transfer.getId(), "existing", Instant.EPOCH)));
            assertThatThrownBy(() -> service.settle(event)).isInstanceOf(PermanentSettlementException.class)
                    .hasMessageContaining("existing settlement");
            assertThatThrownBy(() -> service.markFailed(event)).isInstanceOf(PermanentSettlementException.class)
                    .hasMessageContaining("existing settlement");
            assertThat(transfer.getStatus()).isEqualTo(TransferStatus.POSTED);
            assertThat(meters.get("ledger.settlement.duplicates").counter().count()).isZero();
            assertThat(meters.get("ledger.settlement.failed").counter().count()).isZero();
            verifyNoInteractions(gateway);
        } finally {
            meters.close();
        }
    }

    @Test
    void duplicateMarkerForStillPendingTransferIsNotAHealthyDuplicate() {
        var meters = new SimpleMeterRegistry();
        try {
            var service = new SettlementService(jdbc, transfers, records, gateway, meters);
            var event = event(TransferKind.TRANSFER, transfer.getFromAccountId(), transfer.getToAccountId(), 250, "USD");
            when(jdbc.update(anyString(), eq(SettlementService.CONSUMER), eq(event.eventId()))).thenReturn(0);
            when(transfers.findByIdForUpdate(transfer.getId())).thenReturn(Optional.of(transfer));
            assertThatThrownBy(() -> service.settle(event)).isInstanceOf(PermanentSettlementException.class)
                    .hasMessageContaining("processed marker");
            assertThat(transfer.getStatus()).isEqualTo(TransferStatus.POSTED);
            assertThat(meters.get("ledger.settlement.duplicates").counter().count()).isZero();
            verifyNoInteractions(records, gateway);
        } finally {
            meters.close();
        }
    }

    @Test
    void deadLetterCannotConvertPendingTransferWithProcessedMarkerToFailure() {
        var meters = new SimpleMeterRegistry();
        try {
            var service = new SettlementService(jdbc, transfers, records, gateway, meters);
            var event = event(TransferKind.TRANSFER, transfer.getFromAccountId(), transfer.getToAccountId(), 250, "USD");
            when(transfers.findByIdForUpdate(transfer.getId())).thenReturn(Optional.of(transfer));
            when(records.findByTransferId(transfer.getId())).thenReturn(Optional.empty());
            when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(SettlementService.CONSUMER),
                    eq(event.eventId()))).thenReturn(true);
            assertThatThrownBy(() -> service.markFailed(event)).isInstanceOf(PermanentSettlementException.class)
                    .hasMessageContaining("processed marker");
            assertThat(transfer.getStatus()).isEqualTo(TransferStatus.POSTED);
            assertThat(meters.get("ledger.settlement.failed").counter().count()).isZero();
            verifyNoInteractions(gateway);
        } finally {
            meters.close();
        }
    }

    @Test
    void aSecondEventIdCannotBypassAProcessedRetainedEnvelopeForAPendingTransfer() {
        var meters = new SimpleMeterRegistry();
        try {
            var service = new SettlementService(jdbc, transfers, records, gateway, meters);
            var event = event(TransferKind.TRANSFER, transfer.getFromAccountId(), transfer.getToAccountId(), 250, "USD");
            when(transfers.findByIdForUpdate(transfer.getId())).thenReturn(Optional.of(transfer));
            when(records.findByTransferId(transfer.getId())).thenReturn(Optional.empty());
            when(jdbc.update(anyString(), eq(SettlementService.CONSUMER), eq(event.eventId()))).thenReturn(1);
            when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(SettlementService.CONSUMER),
                    eq(transfer.getId()), eq(event.eventId()))).thenReturn(true);
            assertThatThrownBy(() -> service.settle(event)).isInstanceOf(PermanentSettlementException.class)
                    .hasMessageContaining("another processed envelope");
            assertThatThrownBy(() -> service.markFailed(event)).isInstanceOf(PermanentSettlementException.class)
                    .hasMessageContaining("another processed envelope");
            assertThat(transfer.getStatus()).isEqualTo(TransferStatus.POSTED);
            verifyNoInteractions(gateway);
        } finally {
            meters.close();
        }
    }

    private TransferPostedEvent event(TransferKind kind, UUID from, UUID to, long amount, String currency) {
        return new TransferPostedEvent(UUID.randomUUID(), transfer.getId(), kind, from, to, amount, currency,
                Instant.EPOCH);
    }
}
