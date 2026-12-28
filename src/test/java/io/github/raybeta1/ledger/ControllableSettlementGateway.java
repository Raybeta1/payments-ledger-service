package io.github.raybeta1.ledger;

import io.github.raybeta1.ledger.settlement.PermanentSettlementException;
import io.github.raybeta1.ledger.settlement.SettlementGateway;
import io.github.raybeta1.ledger.settlement.TransientSettlementException;
import io.github.raybeta1.ledger.transfer.TransferPostedEvent;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Test gateway whose behaviour is chosen by transfer amount, because the
 * transfer ID is not known until after the event may already be in flight.
 */
public class ControllableSettlementGateway implements SettlementGateway {

    /** Transfers of this amount fail permanently. */
    public static final long PERMANENT_FAILURE_AMOUNT = 4_041;
    /** Transfers of this amount fail transiently twice, then succeed. */
    public static final long FLAKY_AMOUNT = 5_031;
    /** Transfers of this amount exhaust their transient retries. */
    public static final long TIMEOUT_AMOUNT = 6_113;
    /** First response has no usable reference; a retry returns a valid one. */
    public static final long EMPTY_REFERENCE_AMOUNT = 6_127;

    public final Map<UUID, AtomicInteger> attempts = new ConcurrentHashMap<>();
    public volatile long delayMillis;

    @Override
    public String settle(TransferPostedEvent e) {
        int attempt = attempts.computeIfAbsent(e.transferId(), k -> new AtomicInteger()).incrementAndGet();
        if (e.amount() == PERMANENT_FAILURE_AMOUNT) {
            throw new PermanentSettlementException("card network rejected transfer " + e.transferId());
        }
        if (e.amount() == TIMEOUT_AMOUNT || (e.amount() == FLAKY_AMOUNT && attempt <= 2)) {
            throw new TransientSettlementException("gateway timeout (attempt " + attempt + ")");
        }
        if (e.amount() == EMPTY_REFERENCE_AMOUNT && attempt == 1) {
            return "";
        }
        if (delayMillis > 0) {
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new TransientSettlementException("interrupted");
            }
        }
        return "test_" + e.transferId();
    }
}
