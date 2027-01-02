package io.github.raybeta1.ledger.outbox;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxRepository extends JpaRepository<OutboxEvent, UUID> {

    /**
     * Claims a batch of unpublished events. SKIP LOCKED lets several relay
     * instances run at once without publishing the same rows concurrently.
     */
    @Query(value = """
            select * from outbox_events
            where published_at is null
            order by created_at, id
            limit :limit
            for update skip locked
            """, nativeQuery = true)
    List<OutboxEvent> claimBatch(@Param("limit") int limit);

    long countByPublishedAtIsNull();

    /** Oldest unpublished row, measured on the database clock. */
    @Query(value = """
            select cast(greatest(0, coalesce(extract(epoch from (statement_timestamp() - min(created_at))), 0))
                        as double precision)
            from outbox_events
            where published_at is null
            """, nativeQuery = true)
    double oldestPendingAgeSeconds();
}
