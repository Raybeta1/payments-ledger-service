package io.github.raybeta1.ledger.web;

import java.math.BigDecimal;
import java.util.List;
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
     * @param byCurrency             balances and postings grouped by the currency of their account
     */
    public record LedgerReport(BigDecimal totalBalance, BigDecimal totalDebits, BigDecimal totalCredits, long accountsOutOfBalance,
                               long unbalancedTransfers, boolean consistent, List<CurrencyTotals> byCurrency) {}

    public record CurrencyTotals(String currency, BigDecimal totalBalance, BigDecimal totalDebits,
                                 BigDecimal totalCredits) {
        boolean balanced() {
            return totalBalance.signum() == 0 && totalDebits.compareTo(totalCredits) == 0;
        }
    }

    private final JdbcTemplate jdbc;

    public LedgerAuditController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/admin/ledger/verify")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ) // one consistent snapshot
    public LedgerReport verify() {
        List<CurrencyTotals> currencies = jdbc.query("""
                with balances as (
                    select currency, sum(balance) as balance
                    from accounts
                    group by currency
                ), postings as (
                    select a.currency,
                           sum(e.amount) filter (where e.direction = 'DEBIT') as debits,
                           sum(e.amount) filter (where e.direction = 'CREDIT') as credits
                    from ledger_entries e
                    join accounts a on a.id = e.account_id
                    group by a.currency
                )
                select b.currency, b.balance, coalesce(p.debits, 0) as debits,
                       coalesce(p.credits, 0) as credits
                from balances b
                left join postings p on p.currency = b.currency
                order by b.currency
                """, (rs, row) -> new CurrencyTotals(rs.getString("currency"), rs.getBigDecimal("balance"),
                rs.getBigDecimal("debits"), rs.getBigDecimal("credits")));
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal debits = BigDecimal.ZERO;
        BigDecimal credits = BigDecimal.ZERO;
        for (CurrencyTotals currency : currencies) {
            total = total.add(currency.totalBalance());
            debits = debits.add(currency.totalDebits());
            credits = credits.add(currency.totalCredits());
        }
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
                   or dst.type <> 'USER'
                   or (t.kind = 'TRANSFER' and src.type <> 'USER')
                   or (t.kind = 'DEPOSIT' and (src.type <> 'SYSTEM' or src.owner <> 'SYSTEM:FUNDING'))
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
        boolean ok = badAccounts == 0 && badTransfers == 0 && currencies.stream().allMatch(CurrencyTotals::balanced);
        return new LedgerReport(total, debits, credits, badAccounts, badTransfers, ok, List.copyOf(currencies));
    }
}
