package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.account.InsufficientFundsException;
import io.github.raybeta1.ledger.security.Caller;
import io.github.raybeta1.ledger.transfer.TransferAppService;
import io.github.raybeta1.ledger.transfer.TransferDtos.TransferRequest;
import io.github.raybeta1.ledger.web.LedgerAuditController;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Hammers the transactional core with concurrent transfers. Row locks taken in
 * account-ID order must prevent lost updates (total balance unchanged, no
 * overdrafts) and deadlocks (opposing transfers A->B and B->A).
 */
class LedgerConcurrencyTest extends IntegrationTest {

    static final int ACCOUNTS = 10;
    static final long INITIAL = 10_000;
    static final int TRANSFERS = 1_000;
    static final int THREADS = 32;

    @Autowired TransferAppService transfers;
    @Autowired LedgerAuditController audit;

    record Outcome(int ok, int insufficient, List<Throwable> unexpected) {}

    private Outcome run(List<UUID> accounts, int n, java.util.function.IntFunction<UUID[]> pairFor) throws Exception {
        Caller caller = new Caller("loadtest", true);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger insufficient = new AtomicInteger();
        ConcurrentLinkedQueue<Throwable> unexpected = new ConcurrentLinkedQueue<>();
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(THREADS)) {
            for (int i = 0; i < n; i++) {
                final int idx = i;
                pool.submit(() -> {
                    UUID[] pair = pairFor.apply(idx);
                    long amount = ThreadLocalRandom.current().nextLong(1, 800);
                    try {
                        start.await();
                        transfers.transfer(caller, UUID.randomUUID().toString(),
                                new TransferRequest(pair[0], pair[1], amount, "USD"));
                        ok.incrementAndGet();
                    } catch (InsufficientFundsException e) {
                        insufficient.incrementAndGet();
                    } catch (Throwable t) {
                        unexpected.add(t);
                    }
                    return null;
                });
            }
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(2, TimeUnit.MINUTES)).isTrue();
        }
        return new Outcome(ok.get(), insufficient.get(), new ArrayList<>(unexpected));
    }

    private List<UUID> fundedAccounts(int n) {
        String user = uniqueUser("conc");
        String t = token(user);
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            UUID id = openAccount(t);
            deposit(id, INITIAL);
            ids.add(id);
        }
        return ids;
    }

    @Test
    void concurrentRandomTransfersKeepTotalBalanceInvariant() throws Exception {
        List<UUID> accounts = fundedAccounts(ACCOUNTS);
        long transfersBefore = jdbc.queryForObject("select count(*) from transfers", Long.class);

        Outcome o = run(accounts, TRANSFERS, i -> {
            var r = ThreadLocalRandom.current();
            int a = r.nextInt(ACCOUNTS), b = r.nextInt(ACCOUNTS - 1);
            if (b >= a) b++;
            return new UUID[] {accounts.get(a), accounts.get(b)};
        });

        assertThat(o.unexpected()).as("deadlocks / lost updates / other errors").isEmpty();
        assertThat(o.ok() + o.insufficient()).isEqualTo(TRANSFERS);
        long total = accounts.stream().mapToLong(this::balance).sum();
        assertThat(total).as("money is neither created nor destroyed").isEqualTo(ACCOUNTS * INITIAL);
        assertThat(accounts).allSatisfy(id -> assertThat(balance(id)).isNotNegative());
        long posted = jdbc.queryForObject("select count(*) from transfers", Long.class) - transfersBefore;
        assertThat(posted).isEqualTo(o.ok());
        assertThat(audit.verify().consistent()).isTrue();
    }

    @Test
    void opposingTransfersDoNotDeadlock() throws Exception {
        List<UUID> accounts = fundedAccounts(2);
        UUID a = accounts.get(0), b = accounts.get(1);

        Outcome o = run(accounts, 600, i -> i % 2 == 0 ? new UUID[] {a, b} : new UUID[] {b, a});

        assertThat(o.unexpected()).isEmpty();
        assertThat(balance(a) + balance(b)).isEqualTo(2 * INITIAL);
        assertThat(audit.verify().consistent()).isTrue();
    }
}
