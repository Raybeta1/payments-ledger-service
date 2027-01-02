-- Match the claim ordering, including a stable tie-breaker for simultaneous rows.
create index ix_outbox_unpublished_order on outbox_events (created_at, id) where published_at is null;
drop index ix_outbox_unpublished;
