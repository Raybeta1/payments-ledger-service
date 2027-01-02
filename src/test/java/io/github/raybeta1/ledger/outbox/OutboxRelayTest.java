package io.github.raybeta1.ledger.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;

import io.github.raybeta1.ledger.config.LedgerProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

class OutboxRelayTest {
    @Test
    @SuppressWarnings("unchecked")
    void acknowledgementTimeoutDoesNotMarkAnAlreadyAcknowledgedRowPublished() throws Exception {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var tx = new TransactionTemplate() {
            @Override
            public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                return callback.doInTransaction(new SimpleTransactionStatus());
            }
        };
        var first = new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}");
        var second = new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}");
        var acknowledged = (CompletableFuture<SendResult<String, String>>) mock(CompletableFuture.class);
        var timedOut = (CompletableFuture<SendResult<String, String>>) mock(CompletableFuture.class);
        when(repository.claimBatch(10)).thenReturn(List.of(first, second));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(acknowledged, timedOut);
        when(timedOut.get(anyLong(), eq(TimeUnit.NANOSECONDS))).thenThrow(new TimeoutException());
        var settings = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null);
        var meters = new SimpleMeterRegistry();
        try {
            var relay = new OutboxRelay(repository, kafka, tx, settings, meters);
            assertThatThrownBy(relay::relayBatch).hasCauseInstanceOf(TimeoutException.class);
            var firstWait = ArgumentCaptor.forClass(Long.class);
            var secondWait = ArgumentCaptor.forClass(Long.class);
            verify(acknowledged).get(firstWait.capture(), eq(TimeUnit.NANOSECONDS));
            verify(timedOut).get(secondWait.capture(), eq(TimeUnit.NANOSECONDS));
            assertThat(firstWait.getValue()).isBetween(0L, TimeUnit.SECONDS.toNanos(10));
            assertThat(secondWait.getValue()).isBetween(0L, firstWait.getValue());
            assertThat(first.getPublishedAt()).isNull();
            assertThat(second.getPublishedAt()).isNull();
            assertThat(meters.get("ledger.outbox.published").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void interruptedSchedulerDoesNotClaimAnotherBatch() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var tx = mock(TransactionTemplate.class);
        var settings = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null);
        var meters = new SimpleMeterRegistry();
        try {
            var relay = new OutboxRelay(repository, kafka, tx, settings, meters);
            Thread.currentThread().interrupt();
            relay.poll();
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verifyNoInteractions(tx, kafka);
            assertThat(meters.get("ledger.outbox.poll.failures").counter().count()).isZero();
        } finally {
            Thread.interrupted();
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void continuousBacklogYieldsAfterThePerPollBatchBudget() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var settings = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null);
        var meters = new SimpleMeterRegistry();
        try {
            var relay = spy(new OutboxRelay(repository, kafka, mock(TransactionTemplate.class), settings, meters));
            doReturn(10).when(relay).relayBatch();

            relay.poll();

            verify(relay, times(OutboxRelay.MAX_BATCHES_PER_POLL)).relayBatch();
            assertThat(meters.get("ledger.outbox.poll.failures").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void shortBatchEndsThePollAfterDrainingAvailableRows() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var settings = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null);
        var meters = new SimpleMeterRegistry();
        try {
            var relay = spy(new OutboxRelay(repository, kafka, mock(TransactionTemplate.class), settings, meters));
            doReturn(10, 3).when(relay).relayBatch();
            relay.poll();
            verify(relay, times(2)).relayBatch();
            assertThat(meters.get("ledger.outbox.poll.failures").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void failedScheduledPollEmitsFailureMetricWithoutCountingPublishedEvents() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var tx = mock(TransactionTemplate.class);
        var settings = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null);
        var meters = new SimpleMeterRegistry();
        try {
            var relay = spy(new OutboxRelay(repository, kafka, tx, settings, meters));
            doThrow(new IllegalStateException("broker unavailable")).when(relay).relayBatch();

            relay.poll();

            assertThat(meters.get("ledger.outbox.poll.failures").counter().count()).isEqualTo(1);
            assertThat(meters.get("ledger.outbox.published").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void scheduledFailureLogsTypeNotExceptionPayload() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var meters = new SimpleMeterRegistry();
        var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(OutboxRelay.class);
        var appender = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            var relay = spy(new OutboxRelay(repository, kafka, mock(TransactionTemplate.class),
                    new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null), meters));
            doThrow(new IllegalStateException("private-event-payload")).when(relay).relayBatch();
            relay.poll();
            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.getFirst().getFormattedMessage())
                    .contains("IllegalStateException").doesNotContain("private-event-payload");
            assertThat(appender.list.getFirst().getThrowableProxy()).isNull();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void interruptedPublishWaitRetainsTheSignalAndLeavesTheRowUnpublished() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var tx = new TransactionTemplate() {
            @Override
            public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                return callback.doInTransaction(new SimpleTransactionStatus());
            }
        };
        var event = new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}");
        when(repository.claimBatch(10)).thenReturn(List.of(event));
        var interrupted = (CompletableFuture<SendResult<String, String>>) mock(CompletableFuture.class);
        when(kafka.send(any(ProducerRecord.class))).thenReturn(interrupted);
        try {
            when(interrupted.get(anyLong(), eq(TimeUnit.NANOSECONDS))).thenThrow(new InterruptedException());
        } catch (InterruptedException | java.util.concurrent.ExecutionException | TimeoutException impossible) {
            throw new AssertionError(impossible);
        }
        var settings = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null);
        var meters = new SimpleMeterRegistry();
        try {
            var relay = new OutboxRelay(repository, kafka, tx, settings, meters);
            try {
                assertThatThrownBy(relay::relayBatch)
                        .isInstanceOf(IllegalStateException.class)
                        .hasCauseInstanceOf(InterruptedException.class);
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
                assertThat(event.getPublishedAt()).isNull();
                assertThat(meters.get("ledger.outbox.published").counter().count()).isZero();
            } finally {
                Thread.interrupted();
            }
        } finally {
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void interruptionDuringSubmissionDoesNotSendRemainingClaimedRows() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var tx = new TransactionTemplate() {
            @Override
            public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                return callback.doInTransaction(new SimpleTransactionStatus());
            }
        };
        var first = new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}");
        var second = new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}");
        when(repository.claimBatch(10)).thenReturn(List.of(first, second));
        when(kafka.send(any(ProducerRecord.class))).thenAnswer(invocation -> {
            Thread.currentThread().interrupt();
            return CompletableFuture.completedFuture(null);
        });
        var settings = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null);
        var meters = new SimpleMeterRegistry();
        try {
            var relay = new OutboxRelay(repository, kafka, tx, settings, meters);
            assertThatThrownBy(relay::relayBatch).hasCauseInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            verify(kafka, times(1)).send(any(ProducerRecord.class));
            assertThat(first.getPublishedAt()).isNull();
            assertThat(second.getPublishedAt()).isNull();
            assertThat(meters.get("ledger.outbox.published").counter().count()).isZero();
        } finally {
            Thread.interrupted();
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void interruptAfterFinalAcknowledgementLeavesRowPending() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var tx = new TransactionTemplate() {
            @Override
            public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                return callback.doInTransaction(new SimpleTransactionStatus());
            }
        };
        var event = new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}");
        when(repository.claimBatch(10)).thenReturn(List.of(event));
        when(kafka.send(any(ProducerRecord.class))).thenAnswer(invocation -> {
            Thread.currentThread().interrupt();
            return CompletableFuture.completedFuture(null);
        });
        var meters = new SimpleMeterRegistry();
        try {
            var relay = new OutboxRelay(repository, kafka, tx,
                    new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null), meters);
            assertThatThrownBy(relay::relayBatch).hasCauseInstanceOf(InterruptedException.class);
            assertThat(event.getPublishedAt()).isNull();
            assertThat(meters.get("ledger.outbox.published").counter().count()).isZero();
        } finally {
            Thread.interrupted();
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void slowProducerAdmissionDoesNotSubmitTheRestOfTheBatch() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var tx = new TransactionTemplate() {
            @Override
            public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                return callback.doInTransaction(new SimpleTransactionStatus());
            }
        };
        var rows = java.util.stream.IntStream.range(0, 3)
                .mapToObj(i -> new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}"))
                .toList();
        when(repository.claimBatch(10)).thenReturn(rows);
        var clock = new java.util.concurrent.atomic.AtomicLong();
        when(kafka.send(any(ProducerRecord.class))).thenAnswer(invocation -> {
            clock.addAndGet(TimeUnit.SECONDS.toNanos(5));
            return CompletableFuture.completedFuture(null);
        });
        var meters = new SimpleMeterRegistry();
        try {
            var relay = new OutboxRelay(repository, kafka, tx,
                    new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null),
                    meters, clock::get);
            assertThatThrownBy(relay::relayBatch).hasMessage("kafka send admission budget exhausted");
            verify(kafka, times(2)).send(any(ProducerRecord.class));
            assertThat(rows).allSatisfy(row -> assertThat(row.getPublishedAt()).isNull());
            assertThat(meters.get("ledger.outbox.published").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void failedKafkaAcknowledgementLeavesTheWholeBatchUnpublished() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var tx = new TransactionTemplate() {
            @Override
            public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                return callback.doInTransaction(new SimpleTransactionStatus());
            }
        };
        var first = new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}");
        var second = new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}");
        when(repository.claimBatch(10)).thenReturn(List.of(first, second));
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(null))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker unavailable")));
        var settings = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null);
        var meters = new SimpleMeterRegistry();
        try {
            var relay = new OutboxRelay(repository, kafka, tx, settings, meters);
            assertThatThrownBy(relay::relayBatch).isInstanceOf(IllegalStateException.class)
                    .hasMessage("kafka publish failed");
            assertThat(first.getPublishedAt()).isNull();
            assertThat(second.getPublishedAt()).isNull();
            assertThat(meters.get("ledger.outbox.published").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void synchronousSendFailureAfterAnEarlierSendLeavesTheEntireBatchPending() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var tx = new TransactionTemplate() {
            @Override
            public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                return callback.doInTransaction(new SimpleTransactionStatus());
            }
        };
        var first = new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}");
        var second = new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}");
        when(repository.claimBatch(10)).thenReturn(List.of(first, second));
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(null))
                .thenThrow(new IllegalStateException("producer unavailable"));
        var settings = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null);
        var meters = new SimpleMeterRegistry();
        try {
            var relay = new OutboxRelay(repository, kafka, tx, settings, meters);
            assertThatThrownBy(relay::relayBatch).hasMessage("producer unavailable");
            assertThat(first.getPublishedAt()).isNull();
            assertThat(second.getPublishedAt()).isNull();
            assertThat(meters.get("ledger.outbox.published").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void commitFailureAfterAcknowledgementDoesNotIncrementThePublishedCounter() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var tx = new TransactionTemplate() {
            @Override
            public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                callback.doInTransaction(new SimpleTransactionStatus());
                throw new IllegalStateException("database commit failed");
            }
        };
        var event = new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}");
        when(repository.claimBatch(10)).thenReturn(List.of(event));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
        var settings = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null);
        var meters = new SimpleMeterRegistry();
        try {
            var relay = new OutboxRelay(repository, kafka, tx, settings, meters);
            assertThatThrownBy(relay::relayBatch).hasMessage("database commit failed");
            verify(kafka).send(any(ProducerRecord.class));
            // A managed entity may have been changed inside the failed transaction;
            // this mock checks the metric boundary, not persisted rollback behavior.
            assertThat(meters.get("ledger.outbox.published").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void pollingAnEmptyOutboxMakesNoKafkaCallsAndDoesNotCountPublishes() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var tx = new TransactionTemplate() {
            @Override
            public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                return callback.doInTransaction(new SimpleTransactionStatus());
            }
        };
        when(repository.claimBatch(10)).thenReturn(List.of());
        var settings = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null);
        var meters = new SimpleMeterRegistry();
        try {
            assertThat(new OutboxRelay(repository, kafka, tx, settings, meters).relayBatch()).isZero();
            verifyNoInteractions(kafka);
            assertThat(meters.get("ledger.outbox.published").counter().count()).isZero();
        } finally {
            meters.close();
        }
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void successfulPublishUsesTheAggregateKeyAndPreservesTheEventHeaders() {
        var repository = mock(OutboxRepository.class);
        var kafka = (KafkaTemplate<String, String>) mock(KafkaTemplate.class);
        var tx = new TransactionTemplate() {
            @Override
            public <T> T execute(org.springframework.transaction.support.TransactionCallback<T> callback) {
                return callback.doInTransaction(new SimpleTransactionStatus());
            }
        };
        var event = new OutboxEvent(UUID.randomUUID(), "Transfer", UUID.randomUUID(), "TransferPosted", "{}");
        when(repository.claimBatch(10)).thenReturn(List.of(event));
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));
        var settings = new LedgerProperties(null, null, new LedgerProperties.Outbox("posted", 10, true), null);
        var meters = new SimpleMeterRegistry();
        try {
            assertThat(new OutboxRelay(repository, kafka, tx, settings, meters).relayBatch()).isEqualTo(1);
            ArgumentCaptor<ProducerRecord> capture = ArgumentCaptor.forClass(ProducerRecord.class);
            verify(kafka).send(capture.capture());
            var record = capture.getValue();
            assertThat(record.topic()).isEqualTo("posted");
            assertThat(record.key()).isEqualTo(event.getAggregateId().toString());
            assertThat(record.value()).isEqualTo(event.getPayload());
            assertThat(new String(record.headers().lastHeader(OutboxRelay.EVENT_ID_HEADER).value(),
                    StandardCharsets.UTF_8)).isEqualTo(event.getId().toString());
            assertThat(new String(record.headers().lastHeader(OutboxRelay.EVENT_TYPE_HEADER).value(),
                    StandardCharsets.UTF_8)).isEqualTo(event.getEventType());
            assertThat(event.getPublishedAt()).isNotNull();
            assertThat(meters.get("ledger.outbox.published").counter().count()).isEqualTo(1);
        } finally {
            meters.close();
        }
    }
}
