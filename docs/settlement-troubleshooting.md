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

## Avoid duplicate payments

- If the original HTTP outcome is unclear, retry the exact same body and `Idempotency-Key` under the original caller. Do not use a new key just because settlement is slow.
- The ledger audit checks accounting invariants. A clean audit does not imply that downstream settlement has succeeded.
- The settlement consumer deduplicates successful deliveries by the event ID in the payload. A dead-letter record without a usable envelope is retained for inspection and cannot reliably identify a transfer to update.
- This demo has no manual settlement replay API. Diagnose before replaying messages or creating a replacement transfer; don't edit posted ledger rows to make a dashboard look healthy.

Start with the [local demo](../README.md#run-a-local-demo) to reproduce a healthy transfer and an idempotent retry.
