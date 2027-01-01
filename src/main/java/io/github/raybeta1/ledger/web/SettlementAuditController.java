package io.github.raybeta1.ledger.web;

import io.github.raybeta1.ledger.settlement.SettlementService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Persisted settlement state, separate from the debit/credit audit (admin only). */
@RestController
public class SettlementAuditController {
    public record SettlementReport(long posted, long settled, long settlementFailed, long unknownStatus,
                                   double oldestPostedAgeSeconds, long missingRecords, long unexpectedRecords,
                                   long timestampMismatches, long pendingWithProcessedMarkers,
                                   boolean recordsConsistent) {}

    private final JdbcTemplate jdbc;

    public SettlementAuditController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/admin/ledger/settlements")
    @Transactional(readOnly = true)
    public SettlementReport verify() {
        // Aggregate once on the database clock, independent of process-local counters.
        return jdbc.queryForObject("""
                select count(*) filter (where t.status = 'POSTED') as posted,
                       count(*) filter (where t.status = 'SETTLED') as settled,
                       count(*) filter (where t.status = 'SETTLEMENT_FAILED') as failed,
                       count(*) filter (where t.status not in ('POSTED', 'SETTLED', 'SETTLEMENT_FAILED')) as unknowns,
                       cast(greatest(0, coalesce(extract(epoch from (
                            statement_timestamp() - (min(t.created_at) filter (where t.status = 'POSTED')))), 0))
                            as double precision) as oldest_age,
                       count(*) filter (where t.status = 'SETTLED' and s.id is null) as missing_records,
                       count(*) filter (where t.status <> 'SETTLED' and s.id is not null) as unexpected_records,
                       count(*) filter (
                           where (t.status = 'SETTLED' and (t.settled_at is null
                                  or (s.id is not null and s.settled_at is distinct from t.settled_at)))
                              or (t.status <> 'SETTLED' and t.settled_at is not null)
                       ) as timestamp_mismatches,
                       count(*) filter (where t.status = 'POSTED' and exists (
                           select 1 from outbox_events e
                           join processed_events p on p.event_id = e.id and p.consumer = ?
                           where e.aggregate_type = 'Transfer' and e.event_type = 'TransferPosted'
                             and e.aggregate_id = t.id
                       )) as pending_with_markers
                from transfers t
                left join settlements s on s.transfer_id = t.id
                """, (rs, row) -> {
            long unknown = rs.getLong("unknowns");
            long missing = rs.getLong("missing_records");
            long unexpected = rs.getLong("unexpected_records");
            long mismatches = rs.getLong("timestamp_mismatches");
            long pendingMarkers = rs.getLong("pending_with_markers");
            return new SettlementReport(rs.getLong("posted"), rs.getLong("settled"), rs.getLong("failed"),
                    unknown, rs.getDouble("oldest_age"), missing, unexpected, mismatches, pendingMarkers,
                    unknown == 0 && missing == 0 && unexpected == 0 && mismatches == 0 && pendingMarkers == 0);
        }, SettlementService.CONSUMER);
    }
}
