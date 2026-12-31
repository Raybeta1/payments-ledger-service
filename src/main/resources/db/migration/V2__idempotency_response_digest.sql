-- New responses get an integrity digest in the same transaction as the posting.
-- Existing rows remain readable; do not bless old payloads by backfilling hashes.
alter table idempotency_keys add column response_digest varchar(64);
