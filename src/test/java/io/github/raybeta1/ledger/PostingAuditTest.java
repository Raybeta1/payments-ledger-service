package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.web.LedgerAuditController;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class PostingAuditTest extends IntegrationTest {
    @Autowired LedgerAuditController audit;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void auditDetectsACurrencyMismatchEvenWhenAmountsAndBalancesMatch() {
        String token = token(uniqueUser("audit-currency"));
        UUID from = openAccount(token), to = openAccount(token);
        deposit(from, 500);
        var posted = transfer(token, UUID.randomUUID().toString(), from, to, 100);
        assertThat(posted.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID id = UUID.fromString((String) posted.getBody().get("id"));

        var fixture = new TransactionTemplate(transactions);
        fixture.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        fixture.executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            assertThat(jdbc.update("update transfers set currency = 'EUR' where id = ?", id)).isEqualTo(1);
            var report = audit.verify();
            assertThat(report.accountsOutOfBalance()).isZero();
            assertThat(report.unbalancedTransfers()).isEqualTo(1);
            assertThat(report.consistent()).isFalse();
        });
    }

    @Test
    void auditReportsCachedBalanceDriftWithoutChangingTheLedger() {
        String token = token(uniqueUser("audit-balance"));
        UUID account = openAccount(token);
        deposit(account, 500);
        var fixture = new TransactionTemplate(transactions);
        fixture.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        fixture.executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            jdbc.update("update accounts set balance = balance + 1 where id = ?", account);
            var report = audit.verify();
            assertThat(report.accountsOutOfBalance()).isEqualTo(1);
            assertThat(report.unbalancedTransfers()).isZero();
            assertThat(report.consistent()).isFalse();
        });
        assertThat(audit.verify().consistent()).isTrue();
    }

    @Test
    void auditDetectsTransfersThatHaveNoLedgerEntriesAtAll() {
        String token = token(uniqueUser("audit-missing-entries"));
        UUID from = openAccount(token), to = openAccount(token);
        deposit(from, 500);
        var posted = transfer(token, UUID.randomUUID().toString(), from, to, 200);
        assertThat(posted.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID id = UUID.fromString((String) posted.getBody().get("id"));

        var fixture = new TransactionTemplate(transactions);
        fixture.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        fixture.executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            assertThat(jdbc.update("delete from ledger_entries where transfer_id = ?", id)).isEqualTo(2);
            var report = audit.verify();
            assertThat(report.accountsOutOfBalance()).isEqualTo(2);
            assertThat(report.unbalancedTransfers()).isEqualTo(1);
            assertThat(report.consistent()).isFalse();
        });
    }

    @Test
    void auditDetectsAUserFundedPostingMisclassifiedAsADeposit() {
        String token = token(uniqueUser("audit-kind"));
        UUID from = openAccount(token), to = openAccount(token);
        deposit(from, 500);
        var posted = transfer(token, UUID.randomUUID().toString(), from, to, 100);
        assertThat(posted.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID id = UUID.fromString((String) posted.getBody().get("id"));

        var fixture = new TransactionTemplate(transactions);
        fixture.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        fixture.executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            assertThat(audit.verify().consistent()).isTrue();
            jdbc.update("update transfers set kind = 'DEPOSIT' where id = ?", id);
            var report = audit.verify();
            assertThat(report.accountsOutOfBalance()).isZero();
            assertThat(report.unbalancedTransfers()).isEqualTo(1);
            assertThat(report.consistent()).isFalse();
        });
    }

    @Test
    void auditRejectsPostingsThatDoNotMatchTheTransferAmount() {
        String token = token(uniqueUser("audit-amount"));
        UUID from = openAccount(token), to = openAccount(token);
        deposit(from, 500);
        var posted = transfer(token, UUID.randomUUID().toString(), from, to, 100);
        assertThat(posted.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        UUID id = UUID.fromString((String) posted.getBody().get("id"));

        var fixture = new TransactionTemplate(transactions);
        fixture.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        fixture.executeWithoutResult(tx -> {
            tx.setRollbackOnly();
            assertThat(audit.verify().consistent()).isTrue();
            jdbc.update("update transfers set amount = ? where id = ?", 110L, id);
            var report = audit.verify();
            assertThat(report.accountsOutOfBalance()).isZero();
            assertThat(report.unbalancedTransfers()).isEqualTo(1);
            assertThat(report.consistent()).isFalse();
        });
    }
}
