package io.github.raybeta1.ledger.web;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Aggregate database diagnostics for retained TransferPosted envelopes, admin only. */
@RestController
public class OutboxAuditController {
    public record OutboxReport(long pending, long published, double oldestPendingAgeSeconds) {}

    private final JdbcTemplate jdbc;

    public OutboxAuditController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/admin/ledger/outbox")
    @Transactional(readOnly = true)
    public OutboxReport verify() {
        return jdbc.queryForObject("""
                select count(*) filter (where published_at is null) as pending,
                       count(*) filter (where published_at is not null) as published,
                       cast(greatest(0, coalesce(extract(epoch from (
                            statement_timestamp() - (min(created_at) filter (where published_at is null)))), 0))
                            as double precision) as oldest_age
                from outbox_events
                where aggregate_type = 'Transfer' and event_type = 'TransferPosted'
                """, (rs, row) -> new OutboxReport(rs.getLong("pending"), rs.getLong("published"),
                        rs.getDouble("oldest_age")));
    }
}
