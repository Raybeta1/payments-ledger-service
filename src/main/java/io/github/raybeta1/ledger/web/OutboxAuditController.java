package io.github.raybeta1.ledger.web;

import io.github.raybeta1.ledger.outbox.OutboxPayloadAudit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Aggregate database diagnostics for retained TransferPosted envelopes, admin only. */
@RestController
public class OutboxAuditController {
    public record OutboxReport(long pending, long published, double oldestPendingAgeSeconds,
                               long missingTransfers, long duplicateTransfers, long orphanEvents, long payloadMismatches,
                               boolean recordsConsistent) {}

    private final JdbcTemplate jdbc;
    private final OutboxPayloadAudit payloads;

    public OutboxAuditController(JdbcTemplate jdbc, OutboxPayloadAudit payloads) {
        this.jdbc = jdbc;
        this.payloads = payloads;
    }

    @GetMapping("/api/admin/ledger/outbox")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OutboxReport verify() {
        long mismatches = payloads.countMismatches();
        return jdbc.queryForObject("""
                with events as (
                    select aggregate_id, created_at, published_at
                    from outbox_events
                    where aggregate_type = 'Transfer' and event_type = 'TransferPosted'
                ), event_summary as (
                    select count(*) filter (where published_at is null) as pending,
                           count(*) filter (where published_at is not null) as published,
                           cast(greatest(0, coalesce(extract(epoch from (
                                statement_timestamp() - (min(created_at) filter (where published_at is null)))), 0))
                                as double precision) as oldest_age
                    from events
                ), envelopes as (
                    select aggregate_id, count(*) as n from events group by aggregate_id
                ), reconciliation as (
                    select count(*) filter (where t.id is not null and e.aggregate_id is null) as missing,
                           count(*) filter (where t.id is not null and e.n > 1) as duplicates,
                           coalesce(sum(e.n) filter (where t.id is null), 0) as orphans
                    from transfers t full join envelopes e on e.aggregate_id = t.id
                )
                select * from event_summary cross join reconciliation
                """, (rs, row) -> {
            long missing = rs.getLong("missing");
            long duplicates = rs.getLong("duplicates");
            long orphans = rs.getLong("orphans");
            return new OutboxReport(rs.getLong("pending"), rs.getLong("published"), rs.getDouble("oldest_age"),
                    missing, duplicates, orphans, mismatches,
                    missing == 0 && duplicates == 0 && orphans == 0 && mismatches == 0);
        });
    }
}
