# Settlement troubleshooting

A successful transfer response confirms that the ledger posted the transfer. It does not confirm that the asynchronous settlement worker has finished. Use `GET /api/transfers/{id}` to check the current state; a replay of `POST /api/transfers` returns the stored original response, not the current state.

| State | Meaning | First check |
| --- | --- | --- |
| `POSTED` | The ledger transaction committed and settlement is pending. | Check the outbox backlog, application logs and Kafka consumer lag. |
| `SETTLED` | The settlement worker recorded a successful settlement. | No settlement action needed. |
| `SETTLEMENT_FAILED` | A dead-lettered event was associated with this transfer and it was still pending. | Inspect the dead-letter record and the cause before considering recovery. |

## Diagnose a local Compose stack

1. Check container status with `docker compose ps`.
2. Read recent application and broker logs with `docker compose logs --tail=100 app kafka`.
3. Check application health at `http://localhost:8080/actuator/health`. Application health alone is not proof that all outbox events are published.
4. Check `ledger.outbox.pending`, `ledger.outbox.published`, and the settlement counters for successes, duplicates, and failures through Actuator or Prometheus. A growing pending count points to publication lag; it doesn't prove any event was lost.
5. Use the transfer ID to correlate the transfer with the broker message key. Identify a specific event with its event ID; duplicates can occur when the broker acknowledges a publish before the relay's database transaction commits.

Check `ledger.outbox.oldest.pending.age` (seconds) alongside the count. A
small backlog with steadily rising age can still mean a stuck publisher.
The gauge is zero when no rows are pending, ignores published history, and
is not Kafka consumer lag. Both outbox gauges observe the shared database;
do not sum them across relay instances.

The relay waits up to ten seconds for Kafka acknowledgements per batch
after issuing the sends. Producer admission has a separate ten-second
monotonic budget checked before each send, plus Kafka's five-second
metadata/buffer wait limit per call. A call already in progress can overrun
the admission budget; this is not a hard end-to-end transaction deadline. If a wait times out, the batch remains pending and a later poll
can retry it; Kafka may already have acknowledged some of its events. A relay
interrupted during submission stops issuing the remaining sends and leaves the
batch pending rather than recording publication after the interrupt.

If `ledger.outbox.poll.failures` keeps rising, check the application log
for the failure type, then inspect broker connectivity, database health and
backlog age. The relay intentionally does not log arbitrary exception text. This counter increments once per
failed scheduled poll, not once per unpublished event. A full poll drains at
most ten batches before yielding; a large backlog can take several polls
to clear even after the underlying failure is resolved.

If dead-letter publication fails, the consumer treats recovery as failed.
Check `ledger_settlement_dlt_publish_failures_total` for source-to-DLT
publication failures; this is distinct from failures consuming an existing DLT record.
Check the health of the broker and the dead-letter topic before assuming
there is a DLT record for the source event.

## Verify the retained outbox envelopes

`GET /api/admin/ledger/outbox` reports the database's retained
`TransferPosted` envelopes (including deposit transfers) in one read-only
snapshot, independent of process-local counters. Check `pending`, `published`,
and `oldestPendingAgeSeconds` for publication lag. The record reconciliation
counts transfers lacking an envelope (`missingTransfers`), transfers with
multiple envelopes (`duplicateTransfers`, counted once per transfer), and
envelope rows with no matching transfer (`orphanEvents`), and matched envelope
rows with invalid JSON or posting data that disagrees with their retained event
ID or transfer (`payloadMismatches`). An orphan is already counted separately,
so only envelopes with a corresponding transfer are included in the payload
mismatch count. A discrepancy in several payload fields counts as one row.
`recordsConsistent` is true when all four discrepancy counts are zero,
including while an envelope is awaiting publication.

A repeated Kafka delivery of the same envelope is not a duplicate database
row. A published row does not establish that a consumer has processed the
event. This check assumes the current no-retention-deletion model, checks retained payload identity and financial fields but does not inspect broker
contents, contact an external gateway, or repair or republish rows. The posting timestamp
must match the stored transfer creation time, allowing differences strictly below
one microsecond for PostgreSQL timestamp precision.
Investigate discrepancies before attempting any manual recovery. It is an
on-demand administrative scan, not a high-frequency health probe.

## Check durable settlement records

Use the administrator-only `GET /api/admin/ledger/settlements` endpoint for
a single database statement's snapshot, rather than summing process counters
that may have reset.

| Field | Meaning |
| --- | --- |
| `posted` | Count of transfers, including deposits, still awaiting settlement. |
| `settled` / `settlementFailed` | The two terminal status counts. |
| `oldestPostedAgeSeconds` | Age of the oldest pending transfer on the database clock, zero when none or if the clock is behind its creation time. |
| `unknownStatus` | Rows whose status is not one of the three known states. |
| `missingRecords` | Transfers marked settled without their settlement row. |
| `unexpectedRecords` | Settlement rows linked to transfers not marked settled. |
| `timestampMismatches` | Settled transfers without a settlement timestamp, disagreements between the two stored timestamps, or a non-settled transfer with a settlement timestamp. |
| `pendingWithProcessedMarkers` | Distinct pending transfers with a committed settlement-consumer marker for a retained envelope. |
| `recordsConsistent` | All five diagnostic discrepancy counts are zero. |

These checks do not contact the gateway, prove that an external payment settled,
or repair discrepancies. A terminal failure can have consistent records.
Compare pending age with the outbox age: once an event is published, settlement
may still take time in the consumer. Neither value by itself measures Kafka
offset lag. The report scans stored transfer and settlement data; use it for
diagnostics, not as a high-frequency liveness probe. Run the accounting audit
separately for debit and credit invariants.

## What the counters can tell you

- `ledger.transfers.posted` counts committed ledger writes, including deposits.
  Transport retries that replay an existing response are not additional postings.
- `ledger.idempotency.replays` counts decoded replay responses; it does not count
  new transfers or keys reused with a different request.
- `ledger.settlement.settled` and `ledger.settlement.failed` count committed status
  changes. The duplicate counter instead tracks deliveries skipped by the consumer.
- Counters are per application instance and reset on restart. Sum counter rates
  across instances and use the transfer ID to look up an individual outcome.

## Avoid duplicate payments

If a repeated idempotency key returns an internal error, distinguish an
unavailable application from an incomplete stored response. The latter is
an integrity issue: keep the key and original request, compare the durable
transfer and ledger records, and investigate the stored response without
logging its contents. A new key is a new operation, not a repair of the
original response. A role change can prevent a formerly authorized replay;
only a currently authorized caller can retrieve the relevant transfer.

- If the original HTTP outcome is unclear, retry the exact same body and `Idempotency-Key` under the original caller. Do not use a new key just because settlement is slow.
- The ledger audit checks accounting invariants. A clean audit does not imply that downstream settlement has succeeded.
- The settlement consumer deduplicates successful deliveries by the event ID in the payload. A dead-letter record without a usable envelope is retained for inspection and cannot reliably identify a transfer to update.
- This demo has no manual settlement replay API. Diagnose before replaying messages or creating a replacement transfer; don't edit posted ledger rows to make a dashboard look healthy.

Start with the [local demo](../README.md#run-a-local-demo) to reproduce a healthy transfer and an idempotent retry.

## Recovery after broker or worker interruptions

First separate three cases: an unpublished outbox row, a reported consumer
backlog, or a transfer already in a terminal state. When the broker returns,
outbox publication and consumer catch-up are automatic. Compare the trend in
the pending count and the live transfer state before intervening.

A DLT delivery can mark a still-posted transfer failed if it has no existing
settlement row. A pending transfer with a settlement row is an inconsistent
record, not a healthy duplicate or a safe failure transition. Both consumers
leave it unchanged for investigation; the invalid DLT metric and
`unexpectedRecords` settlement audit field help identify it.
Settlement failure does not reverse
its debit and credit. A later event for an already terminal transfer is
not a recovery mechanism, even with a fresh event ID. Investigate the cause
and reconcile external settlement separately; do not create a replacement
payment unless it is a distinct, authorized operation.

The test suite exercises both cases: a temporarily failing gateway that
eventually settles, and a gateway that exhausts its retries and leaves the
original posting intact. Run them together locally with Docker available:

```sh
./mvnw -B '-Dtest=SettlementTest#transientFailuresAreRetriedWithBackoff+transientRetryExhaustionFailsSettlementWithoutReversingTheLedger' test
```


### Invalid or mismatched envelopes

The Kafka record key must equal the canonical transfer ID in the payload.
If `event-id` or `event-type` headers are supplied, each must appear exactly
once and match the payload ID or `TransferPosted` type respectively. Records
without those optional headers can still be read. A mismatch is a permanent
envelope error on either topic; the DLT consumer does not change transfer
state. These checks detect inconsistent routing and metadata, not forgery.
`ledger_settlement_source_invalid_total` counts rejected source envelopes,
not valid envelopes whose gateway or database processing failed.

A syntactically valid event can still contain a wrong amount, currency, kind,
or account identifier. The settlement service compares these fields against
the locked transfer before invoking the gateway. The dead-letter consumer makes
the same check before transitioning a pending transfer to failure. Missing or
mismatched details leave the transfer unchanged for investigation; do not treat
a dead-letter record alone as proof that the referenced transfer failed.
Watch `ledger_settlement_dlt_invalid_total` and the logged topic, partition,
and offset to locate the preserved record without exposing its payload in logs.
Compare that payload with the stored transfer and outbox record.
This is a consistency check, not message authentication or exactly-once
external settlement.

### A failing dead-letter consumer

An infrastructure failure while processing an existing dead letter is different
from an invalid envelope. The dead-letter consumer keeps its original record
unacknowledged and retries at the configured maximum settlement backoff
interval. It does not publish a second dead-letter topic. The single DLT
partition can therefore be blocked until the failing record can be handled.

Watch `ledger_settlement_dlt_delivery_failures_total` alongside the DLT
consumer group lag and the oldest posted transfer age. A rise in
`ledger_settlement_dlt_recovery_failures_total` means the handler refused to
acknowledge or republish a failed DLT record. Restore database connectivity or
resolve the underlying processing error first; don't reset offsets to hide the
backlog. An invalid envelope that was deliberately inspected and skipped
increments the separate invalid-record counter. Kafka retention still bounds
how long records remain available; monitor lag and retention accordingly.

A gateway reference that is missing, blank, too long for durable storage, or
contains a NUL is treated as an unsuccessful attempt and retried. This is not
evidence that an external settlement did not happen. A production gateway
must use a stable idempotency identity and be reconciled independently.

### Pending transfers with processed markers

A `POSTED` transfer and a committed settlement-consumer marker for its retained
TransferPosted envelope cannot coexist in the normal atomic settlement path.
The settlement audit reports `pendingWithProcessedMarkers` as a transfer count
(not a count of duplicate markers). Redelivery and an alternate event ID
cannot safely resolve this inconsistency automatically; the service refuses
to call the rail or mark the transfer failed. Inspect the retained envelope,
processed marker, transfer and external settlement records together. Do not
delete the marker, force the transfer state, or resend a payment to make the
audit pass. The outbox audit separately detects missing/duplicate envelopes.
