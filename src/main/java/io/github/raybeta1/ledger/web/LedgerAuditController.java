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
     * @param unbalancedTransfers    transfers with incorrect posting accounts, amounts or currency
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
                join accounts src on src.id = t.from_account_id
                join accounts dst on dst.id = t.to_account_id
                where t.currency <> src.currency or t.currency <> dst.currency
                   or exists (
                    select 1
                    from ledger_entries e
                    where e.transfer_id = t.id
                    having count(*) <> 2
                        or count(*) filter (where e.direction = 'DEBIT' and e.account_id = t.from_account_id
                                            and e.amount = t.amount) <> 1
                        or count(*) filter (where e.direction = 'CREDIT' and e.account_id = t.to_account_id
                                            and e.amount = t.amount) <> 1
                )
                """, Long.class);
        boolean ok = total.signum() == 0 && debits.compareTo(credits) == 0 && badAccounts == 0 && badTransfers == 0;
        return new LedgerReport(total, debits, credits, badAccounts, badTransfers, ok);
    }
}
