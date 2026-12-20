package io.github.raybeta1.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raybeta1.ledger.web.LedgerAuditController;
import io.github.raybeta1.ledger.web.LedgerAuditController.CurrencyTotals;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

class CurrencyAuditTest extends IntegrationTest {
    @Autowired LedgerAuditController audit;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void keepsCurrencyTotalsSeparateAndIncludesAccountsWithNoPostings() {
        String owner = token(uniqueUser("audit-currencies"));
        UUID cad = openIn(owner, "CAD");
        UUID jpy = openIn(owner, "JPY");
        openIn(owner, "NOK");
        var before = audit.verify();

        deposit(cad, 650);
        deposit(jpy, 95);

        var after = audit.verify();
        assertThat(after.consistent()).isTrue();
        assertThat(after.byCurrency()).extracting(CurrencyTotals::currency).isSorted();
        for (var currency : Map.of("CAD", 650, "JPY", 95).entrySet()) {
            var old = totals(before, currency.getKey());
            var current = totals(after, currency.getKey());
            assertThat(current.totalBalance()).isZero();
            assertThat(current.totalDebits().subtract(old.totalDebits())).isEqualByComparingTo(currency.getValue().toString());
            assertThat(current.totalCredits().subtract(old.totalCredits())).isEqualByComparingTo(currency.getValue().toString());
        }
        var unused = totals(after, "NOK");
        assertThat(unused.totalBalance()).isZero();
        assertThat(unused.totalDebits()).isZero();
        assertThat(unused.totalCredits()).isZero();
    }

    @Test
    void showsOffsettingCurrencyDriftEvenWhenTheLegacyTotalIsZero() {
        String owner = token(uniqueUser("audit-offsetting"));
        UUID cad = openIn(owner, "CAD");
        UUID jpy = openIn(owner, "JPY");
        deposit(jpy, 10);
        var tx = new TransactionTemplate(transactions);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            assertThat(jdbc.update("update accounts set balance = balance + 1 where id = ?", cad)).isEqualTo(1);
            assertThat(jdbc.update("update accounts set balance = balance - 1 where id = ?", jpy)).isEqualTo(1);
            var report = audit.verify();
            assertThat(report.totalBalance()).isZero();
            assertThat(report.accountsOutOfBalance()).isEqualTo(2);
            assertThat(report.consistent()).isFalse();
            assertThat(totals(report, "CAD").totalBalance()).isEqualByComparingTo("1");
            assertThat(totals(report, "JPY").totalBalance()).isEqualByComparingTo("-1");
        });
        assertThat(audit.verify().consistent()).isTrue();
    }

    private UUID openIn(String owner, String currency) {
        var response = call(HttpMethod.POST, "/api/accounts", owner, Map.of("currency", currency), null);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return UUID.fromString((String) response.getBody().get("id"));
    }

    private CurrencyTotals totals(LedgerAuditController.LedgerReport report, String currency) {
        return report.byCurrency().stream().filter(row -> row.currency().equals(currency)).findFirst().orElseThrow();
    }
}
