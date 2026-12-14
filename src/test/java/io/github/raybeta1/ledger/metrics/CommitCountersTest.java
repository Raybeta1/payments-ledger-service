package io.github.raybeta1.ledger.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.micrometer.core.instrument.Counter;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class CommitCountersTest {
    @Test
    void rollbackDoesNotIncrementTheCounter() {
        var counter = mock(Counter.class);
        TransactionSynchronizationManager.initSynchronization();
        try {
            CommitCounters.incrementAfterCommit(counter);
            var callbacks = TransactionSynchronizationManager.getSynchronizations();
            assertThat(callbacks).hasSize(1);
            callbacks.getFirst().afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            verify(counter, never()).increment();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void incrementsOnlyWhenSpringSignalsCommit() {
        var counter = mock(Counter.class);
        TransactionSynchronizationManager.initSynchronization();
        try {
            CommitCounters.incrementAfterCommit(counter);
            verify(counter, never()).increment();
            TransactionSynchronizationManager.getSynchronizations().getFirst().afterCommit();
            verify(counter).increment();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
