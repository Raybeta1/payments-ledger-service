package io.github.raybeta1.ledger.web;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Persisted settlement state, separate from the debit/credit audit (admin only). */
@RestController
public class SettlementAuditController {
    public record SettlementReport(long posted, long settled, long settlementFailed, long unknownStatus,
                                   double oldestPostedAgeSeconds) {}

    private final JdbcTemplate jdbc;

    public SettlementAuditController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/admin/ledger/settlements")
    @Transactional(readOnly = true)
    public SettlementReport verify() {
        // Aggregate once on the database clock, independent of process-local counters.
        return jdbc.queryForObject("""
                select count(*) filter (where status = 'POSTED') as posted,
                       count(*) filter (where status = 'SETTLED') as settled,
                       count(*) filter (where status = 'SETTLEMENT_FAILED') as failed,
                       count(*) filter (where status not in ('POSTED', 'SETTLED', 'SETTLEMENT_FAILED')) as unknowns,
                       cast(greatest(0, coalesce(extract(epoch from (
                            statement_timestamp() - (min(created_at) filter (where status = 'POSTED')))), 0))
                            as double precision) as oldest_age
                from transfers
                """, (rs, row) -> new SettlementReport(rs.getLong("posted"), rs.getLong("settled"),
                rs.getLong("failed"), rs.getLong("unknowns"), rs.getDouble("oldest_age")));
    }
}
