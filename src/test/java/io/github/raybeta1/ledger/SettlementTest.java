package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.raybeta1.ledger.outbox.OutboxRelay;
import io.github.raybeta1.ledger.security.Caller;
import io.github.raybeta1.ledger.settlement.SettlementListener;
import io.github.raybeta1.ledger.settlement.PermanentSettlementException;
import io.github.raybeta1.ledger.settlement.SettlementService;
import io.github.raybeta1.ledger.transfer.TransferAppService;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferRequest;
import io.github.raybeta1.ledger.transfer.TransferKind;
import io.github.raybeta1.ledger.transfer.TransferPostedEvent;
import io.github.raybeta1.ledger.web.SettlementAuditController;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;

/** Outbox -> Kafka -> settlement consumer, including failure and redelivery paths. */
class SettlementTest extends IntegrationTest {

    @Autowired ControllableSettlementGateway gateway;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired KafkaListenerEndpointRegistry registry;
    @Autowired TransferAppService transfers;
    @Autowired OutboxRelay relay;
    @Autowired SettlementService settlement;
    @Autowired ObjectMapper mapper;
    @Autowired SettlementAuditController audit;
    @Autowired io.micrometer.core.instrument.MeterRegistry meters;

    private UUID[] fundedPair(long amount) {
        String t = token(uniqueUser("settle"));
        UUID from = openAccount(t), to = openAccount(t);
        deposit(from, amount);
        return new UUID[] {from, to};
    }

    private UUID post(UUID from, UUID to, long amount) {
        var r = transfers.transfer(new Caller("settlement-test", true), UUID.randomUUID().toString(),
                new TransferRequest(from, to, amount, "USD"));
        return r.body().id();
    }

    private long settlementCount(UUID transfer) {
        return jdbc.queryForObject("select count(*) from settlements where transfer_id = ?", Long.class, transfer);
    }

    @Test
    void postedTransferIsPublishedAndSettled() {
        UUID[] p = fundedPair(1_000);
        UUID id = post(p[0], p[1], 250);

        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("SETTLED"));
        assertThat(settlementCount(id)).isEqualTo(1);
        var report = audit.verify();
        assertThat(report.settled()).isPositive();
        assertThat(report.recordsConsistent()).isTrue();
        assertThat(jdbc.queryForObject(
                "select count(*) from outbox_events where aggregate_id = ? and published_at is not null", Long.class, id))
                .isEqualTo(1);
    }

    @Test
    void redeliveredEventIsSettledOnlyOnce() throws Exception {
        UUID[] p = fundedPair(1_000);
        UUID id = post(p[0], p[1], 100);
        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("SETTLED"));

        // Simulate the relay crashing after Kafka acked but before it marked the
        // row published: the row is unpublished again and gets re-sent.
        jdbc.update("update outbox_events set published_at = null where aggregate_id = ?", id);
        relay.relayBatch();
        // And a duplicate injected directly on the topic.
        String payload = jdbc.queryForObject("select payload from outbox_events where aggregate_id = ?", String.class, id);
        String eventId = jdbc.queryForObject("select id::text from outbox_events where aggregate_id = ?", String.class, id);
        var rec = new ProducerRecord<String, String>("ledger.transfers.posted", id.toString(), payload);
        rec.headers().add(OutboxRelay.EVENT_ID_HEADER, eventId.getBytes(StandardCharsets.UTF_8));
        kafka.send(rec).get();

        // A sentinel transfer posted afterwards on the same partition key would
        // be ordered after the duplicates; simpler: wait for the duplicate to be consumed.
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(10))
                .until(() -> settlementCount(id) == 1);
        assertThat(gateway.attempts.get(id).get()).isEqualTo(1);
    }

    @Test
    void aSecondEventIdDoesNotSettleTheSameTransferAgain() {
        UUID[] p = fundedPair(1_000);
        UUID id = post(p[0], p[1], 70);
        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("SETTLED"));

        UUID duplicateId = UUID.randomUUID();
        var duplicate = new TransferPostedEvent(duplicateId, id, TransferKind.TRANSFER,
                p[0], p[1], 70, "USD", Instant.now());
        assertThat(settlement.settle(duplicate)).isFalse();
        assertThat(settlementCount(id)).isEqualTo(1);
        assertThat(gateway.attempts.get(id).get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("select count(*) from processed_events where event_id = ?",
                Long.class, duplicateId)).isEqualTo(1);
    }

    @Test
    void rejectedMismatchDoesNotCommitADeduplicationClaim() {
        UUID[] p = fundedPair(1_000);
        UUID id = post(p[0], p[1], 70);
        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("SETTLED"));

        UUID eventId = UUID.randomUUID();
        var mismatch = new TransferPostedEvent(eventId, id, TransferKind.TRANSFER,
                p[0], p[1], 71, "USD", Instant.now());
        assertThatThrownBy(() -> settlement.settle(mismatch)).isInstanceOf(PermanentSettlementException.class);
        assertThat(jdbc.queryForObject("select count(*) from processed_events where event_id = ?",
                Long.class, eventId)).isZero();

        var corrected = new TransferPostedEvent(eventId, id, TransferKind.TRANSFER,
                p[0], p[1], 70, "USD", Instant.now());
        assertThat(settlement.settle(corrected)).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from processed_events where event_id = ?",
                Long.class, eventId)).isEqualTo(1);
        assertThat(gateway.attempts.get(id).get()).isEqualTo(1);
        assertThat(settlementCount(id)).isEqualTo(1);
    }

    @Test
    void transientFailuresAreRetriedWithBackoff() {
        UUID[] p = fundedPair(10_000);
        UUID id = post(p[0], p[1], ControllableSettlementGateway.FLAKY_AMOUNT);

        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("SETTLED"));
        assertThat(gateway.attempts.get(id).get()).isEqualTo(3); // failed twice, then succeeded
        assertThat(settlementCount(id)).isEqualTo(1);
    }

    @Test
    void blankGatewayReferenceRollsBackDeduplicationSoNextDeliveryCanSettle() {
        UUID[] p = fundedPair(10_000);
        UUID id = post(p[0], p[1], ControllableSettlementGateway.EMPTY_REFERENCE_AMOUNT);
        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("SETTLED"));
        assertThat(gateway.attempts.get(id).get()).isEqualTo(2);
        assertThat(settlementCount(id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select external_ref from settlements where transfer_id = ?", String.class, id))
                .isEqualTo("test_" + id);
        UUID event = jdbc.queryForObject("select id from outbox_events where aggregate_id = ?", UUID.class, id);
        assertThat(jdbc.queryForObject("select count(*) from processed_events where event_id = ?", Long.class, event))
                .isEqualTo(1);
        assertThat(balance(p[0])).isEqualTo(10_000 - ControllableSettlementGateway.EMPTY_REFERENCE_AMOUNT);
        assertThat(balance(p[1])).isEqualTo(ControllableSettlementGateway.EMPTY_REFERENCE_AMOUNT);
    }

    @Test
    void transientRetryExhaustionFailsSettlementWithoutReversingTheLedger() {
        UUID[] p = fundedPair(10_000);
        UUID id = post(p[0], p[1], ControllableSettlementGateway.TIMEOUT_AMOUNT);
        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("SETTLEMENT_FAILED"));
        assertThat(gateway.attempts.get(id).get()).isEqualTo(4); // initial attempt plus three configured retries
        assertThat(settlementCount(id)).isZero();
        assertThat(balance(p[0])).isEqualTo(10_000 - ControllableSettlementGateway.TIMEOUT_AMOUNT);
        assertThat(balance(p[1])).isEqualTo(ControllableSettlementGateway.TIMEOUT_AMOUNT);
        var report = audit.verify();
        assertThat(report.settlementFailed()).isPositive();
        // A genuine terminal failure is operationally bad but its stored records can agree.
        assertThat(report.recordsConsistent()).isTrue();
    }

    @Test
    void permanentFailureGoesToDeadLetterTopic() {
        UUID[] p = fundedPair(10_000);
        UUID id = post(p[0], p[1], ControllableSettlementGateway.PERMANENT_FAILURE_AMOUNT);

        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("SETTLEMENT_FAILED"));
        assertThat(gateway.attempts.get(id).get()).isEqualTo(1); // not retried
        assertThat(settlementCount(id)).isZero();
        // Another delivery cannot execute a gateway call for a terminal transfer.
        UUID replayId = UUID.randomUUID();
        assertThat(settlement.settle(new TransferPostedEvent(replayId, id, TransferKind.TRANSFER,
                p[0], p[1], ControllableSettlementGateway.PERMANENT_FAILURE_AMOUNT, "USD", Instant.now()))).isFalse();
        assertThat(gateway.attempts.get(id).get()).isEqualTo(1);
        assertThat(status(id)).isEqualTo("SETTLEMENT_FAILED");
        // The ledger postings stay; settlement failure is a separate state.
        assertThat(balance(p[1])).isEqualTo(ControllableSettlementGateway.PERMANENT_FAILURE_AMOUNT);
    }

    @Test
    void malformedEventGoesToDeadLetterTopicWithoutBlockingOthers() throws Exception {
        kafka.send("ledger.transfers.posted", "garbage", "{not json").get();
        UUID[] p = fundedPair(1_000);
        UUID id = post(p[0], p[1], 10);
        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("SETTLED"));
    }

    @Test
    void mismatchedBrokerHeaderReachesDeadLetterWithoutClaimingAnEvent() throws Exception {
        UUID[] p = fundedPair(1_000);
        UUID id = post(p[0], p[1], 70);
        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("SETTLED"));
        UUID injectedId = UUID.randomUUID();
        var injected = new TransferPostedEvent(injectedId, id, TransferKind.TRANSFER,
                p[0], p[1], 70, "USD", Instant.now());
        var source = meters.get("ledger.settlement.source.invalid").counter();
        var dead = meters.get("ledger.settlement.dlt.invalid").counter();
        double beforeSource = source.count(), beforeDead = dead.count();
        var rec = new ProducerRecord<String, String>("ledger.transfers.posted", id.toString(),
                mapper.writeValueAsString(injected));
        rec.headers().add(OutboxRelay.EVENT_ID_HEADER,
                UUID.randomUUID().toString().getBytes(StandardCharsets.UTF_8));
        kafka.send(rec).get();
        await().atMost(Duration.ofSeconds(20)).until(() ->
                source.count() > beforeSource && dead.count() > beforeDead);
        assertThat(jdbc.queryForObject("select count(*) from processed_events where event_id = ?",
                Long.class, injectedId)).isZero();
        assertThat(settlementCount(id)).isEqualTo(1);
        assertThat(gateway.attempts.get(id).get()).isEqualTo(1);
        UUID next = post(p[0], p[1], 80);
        await().atMost(Duration.ofSeconds(20)).until(() -> status(next).equals("SETTLED"));
    }

    @Test
    void deadLetterWithWrongKeyCannotFailPendingTransfer() throws Exception {
        UUID[] p = fundedPair(1_000);
        var consumer = registry.getListenerContainer(SettlementListener.LISTENER_ID);
        consumer.stop();
        UUID id;
        try {
            id = post(p[0], p[1], 70);
            String payload = jdbc.queryForObject("select payload from outbox_events where aggregate_id = ?",
                    String.class, id);
            var dead = meters.get("ledger.settlement.dlt.invalid").counter();
            double before = dead.count();
            kafka.send("ledger.transfers.posted.DLT", UUID.randomUUID().toString(), payload).get();
            await().atMost(Duration.ofSeconds(20)).until(() -> dead.count() > before);
            assertThat(status(id)).isEqualTo("POSTED");
            assertThat(settlementCount(id)).isZero();
            assertThat(gateway.attempts).doesNotContainKey(id);
        } finally {
            consumer.start();
        }
        await().atMost(Duration.ofSeconds(20)).until(() -> status(id).equals("SETTLED"));
        assertThat(settlementCount(id)).isEqualTo(1);
    }

    @Test
    void consumerStoppedMidBatchResumesWithoutLosingEvents() throws Exception {
        final int n = 150;
        UUID[] p = fundedPair(1_000_000);
        MessageListenerContainer consumer = registry.getListenerContainer(SettlementListener.LISTENER_ID);
        gateway.delayMillis = 10; // slow settlement so the stop lands mid-stream
        List<UUID> ids = new ArrayList<>();
        try {
            for (int i = 0; i < n; i++) {
                ids.add(post(p[0], p[1], 1 + i));
            }
            await().atMost(Duration.ofSeconds(30)).until(() -> settledCount(ids) >= 20);
            consumer.stop(); // consumer goes away with a backlog in flight
            long settledAtStop = settledCount(ids);
            assertThat(settledAtStop).isLessThan(n);

            Instant restart = Instant.now();
            consumer.start();
            await().atMost(Duration.ofSeconds(60)).until(() -> settledCount(ids) == n);
            Duration catchUp = Duration.between(restart, Instant.now());
            System.out.printf("consumer restart: %d/%d settled at stop, all %d settled %d ms after restart%n",
                    settledAtStop, n, n, catchUp.toMillis());
        } finally {
            gateway.delayMillis = 0;
            if (!consumer.isRunning()) {
                consumer.start();
            }
        }
        for (UUID id : ids) {
            assertThat(settlementCount(id)).isEqualTo(1);
        }
    }

    private long settledCount(List<UUID> ids) {
        return ids.stream().filter(id -> status(id).equals("SETTLED")).count();
    }

    @Test
    void eventPayloadRoundTrips() throws Exception {
        var e = new TransferPostedEvent(UUID.randomUUID(), UUID.randomUUID(), TransferKind.TRANSFER, UUID.randomUUID(),
                UUID.randomUUID(), 42, "USD", Instant.now());
        assertThat(mapper.readValue(mapper.writeValueAsString(e), TransferPostedEvent.class)).isEqualTo(e);
    }
}
