package io.github.raybeta1.ledger.web;

import java.math.BigDecimal;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Checks the ledger's invariants (admin only, see SecurityConfig). */
@RestController
public class LedgerAuditController {

    /**
     * @param totalBalance           sum of all balances; always 0 (funding accounts offset customer money)
     * @param totalDebits            sum of all DEBIT entries
     * @param totalCredits           sum of all CREDIT entries; equals totalDebits
     * @param accountsOutOfBalance   accounts whose cached balance differs from the sum of their entries
     * @param unbalancedTransfers    transfers whose entries are not exactly one debit and one equal credit
     */
    public record LedgerReport(BigDecimal totalBalance, BigDecimal totalDebits, BigDecimal totalCredits, long accountsOutOfBalance,
                               long unbalancedTransfers, boolean consistent) {}

    private final JdbcTemplate jdbc;

    public LedgerAuditController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/admin/ledger/verify")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ) // one consistent snapshot
    public LedgerReport verify() {
        BigDecimal total = jdbc.queryForObject("select coalesce(sum(balance), 0) from accounts", BigDecimal.class);
        BigDecimal debits = jdbc.queryForObject(
                "select coalesce(sum(amount), 0) from ledger_entries where direction = 'DEBIT'", BigDecimal.class);
        BigDecimal credits = jdbc.queryForObject(
                "select coalesce(sum(amount), 0) from ledger_entries where direction = 'CREDIT'", BigDecimal.class);
        long badAccounts = jdbc.queryForObject("""
                select count(*) from accounts a
                where a.balance <> coalesce((select sum(case when e.direction = 'CREDIT' then e.amount else -e.amount end)
                                             from ledger_entries e where e.account_id = a.id), 0)
                """, Long.class);
        long badTransfers = jdbc.queryForObject("""
                select count(*) from transfers t
                where (select count(*) from ledger_entries e where e.transfer_id = t.id) <> 2
                   or (select coalesce(sum(case when e.direction = 'CREDIT' then e.amount else -e.amount end), 0)
                       from ledger_entries e where e.transfer_id = t.id) <> 0
                """, Long.class);
        boolean ok = total.signum() == 0 && debits.compareTo(credits) == 0 && badAccounts == 0 && badTransfers == 0;
        return new LedgerReport(total, debits, credits, badAccounts, badTransfers, ok);
    }
}
