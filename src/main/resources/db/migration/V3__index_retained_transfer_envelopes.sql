-- Support targeted reconciliation of a transfer and its retained envelope(s),
-- including already-published rows excluded from the relay backlog index.
create index ix_outbox_transfer_posted_aggregate on outbox_events (aggregate_id, id)
where aggregate_type = 'Transfer' and event_type = 'TransferPosted';
