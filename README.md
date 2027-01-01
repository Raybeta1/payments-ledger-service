# Payments Ledger and Settlement Service

A double-entry payments ledger built with Java 21, Spring Boot 3, Spring Security, Spring Data JPA, PostgreSQL, Redis, Kafka and Testcontainers.

## Design

- **Double-entry ledger**: each transfer writes one DEBIT and one equal CREDIT in the same PostgreSQL transaction as the balance updates. The service locks both account rows (`SELECT … FOR UPDATE`) in ascending account-ID order, which prevents lost updates, and opposing transfers (A→B and B→A) queue instead of deadlocking. Customer balances can't go negative (a CHECK constraint backs this up). System funding accounts offset deposits, so the sum of all balances is always 0. Ordinary transfers use customer accounts on both sides; only administrator deposits can debit the funding account.
- **Idempotency keys**: the `Idempotency-Key` header is claimed with `INSERT … ON CONFLICT DO NOTHING` on a unique (principal, key) key, and the response is stored in the same transaction.
  - An authorized retry gets the stored response back, with the header `Idempotent-Replayed: true`. Transfer retries still check the caller's current ability to access the source account.
  - A missing, malformed, or integrity-invalid stored response fails closed instead of posting again. Do not delete an idempotency row or retry with a new key to work around such a failure; inspect the original posting first.
  - Reusing a key with a different request body returns 422.
  - If several requests arrive with the same key at once, the transfer runs exactly once.
- **Transactional outbox**: events are written to `outbox_events` in the ledger transaction. A relay claims them with `FOR UPDATE SKIP LOCKED`, publishes to Kafka (`acks=all`, idempotent producer) and only then marks them published. A crash between commit and publish can't lose an event; at worst the event is published again.
- **Settlement**: a Kafka consumer settles each transfer idempotently. A `processed_events` row is written in the same transaction as the settlement, so redelivered events are skipped.
  - Transient failures are retried with exponential backoff; permanent failures and malformed events go to `ledger.transfers.posted.DLT`. Only an envelope matching the persisted posting can mark a transfer `SETTLEMENT_FAILED`.
  - Offsets are committed per record, so a consumer that stops mid-stream resumes without losing events.
- **Security and rate limiting**: stateless JWT (HS256). Roles come from the `roles` claim: `USER` can use their own accounts; `ADMIN` can also make deposits and run ledger audits. Each principal gets a Redis token-bucket rate limit, implemented as an atomic Lua script that uses Redis server time. Over the limit, the API returns 429 with `Retry-After`.
- **Observability**: Actuator and Prometheus metrics (transfers posted, outbox pending/published, settlements, duplicates, rate-limit rejections).

## API

| Method | Path | Notes |
|---|---|---|
| POST | `/api/accounts` | `{"currency":"USD"}` |
| GET | `/api/accounts`, `/api/accounts/{id}`, `/api/accounts/{id}/entries` | owner or admin |
| POST | `/api/accounts/{id}/deposits` | ADMIN, `Idempotency-Key` required |
| POST | `/api/transfers` | `Idempotency-Key` required; amounts in minor units |
| GET | `/api/transfers/{id}` | |
| GET | `/api/admin/ledger/settlements` | ADMIN, stored settlement state, backlog age and record reconciliation |
| GET | `/api/admin/ledger/idempotency` | ADMIN, aggregate receipt storage integrity |
| GET | `/api/admin/ledger/outbox` | ADMIN, retained transfer envelopes, backlog age and record reconciliation |
| GET | `/api/admin/ledger/verify` | checks the invariants (balances sum to 0, debits = credits, every balance equals the sum of its entries) |
| POST | `/auth/token` | development only (`DEV_TOKEN_ENDPOINT=true`) |

For paging through older account postings, see the [statement guide](docs/account-statements.md).
For retry and replay behavior, see the [client retry guide](docs/client-retries.md).
For the accounting checks and report fields, see [reading the ledger audit](docs/ledger-audit.md).

## Run a local demo

Requires Docker Compose, Bash, curl and jq. Run this from the repository root.
Use this stack only on a trusted local machine: Compose publishes ports on
127.0.0.1 and enables the development token endpoint with example credentials.
Outside this local demo, disable the development endpoint and supply a
unique, randomly generated signing secret (at least 32 bytes). Startup
rejects the published example keys when development mode is disabled.
Do not expose it to an untrusted network.

```bash
docker compose up -d --build
curl -fsS http://localhost:8080/actuator/health
```

If health is not ready, wait for startup or check `docker compose logs app`.
Run the smoke script. It creates two fresh accounts, funds one, and retries a transfer.

```bash
bash scripts/ledger-smoke.sh
```

The script checks the replay headers, transfer ID, resulting balances, debit
and credit entries, and ledger audit. Amounts are in cents, so the expected balances are $7.50 and $2.50.

To wait for startup and then verify that the same transfer settles through Kafka:

```bash
bash scripts/ledger-smoke.sh --wait-ready --wait-settlement
```

Both waits are bounded. Without these flags the script checks readiness once and
does not wait for settlement. The settlement check polls the existing transfer;
it does not send another payment. If the ledger posts but settlement times out,
check `docker compose logs app kafka` before rerunning the demo. CI runs this
path against a disposable Compose stack, separately from Maven tests.

Stop the local stack with `docker compose down` when finished.

## Tests

Run the full suite with Java 21 and a running Docker daemon:

```bash
./mvnw -B verify
```

Integration tests start PostgreSQL, Kafka and Redis with Testcontainers; do not
start Compose for them. For a focused run without Docker:

```bash
./mvnw -B -Dtest=AccountTest,LedgerAuditControllerTest,OutboxRelayTest,RateLimitAvailabilityTest test
```

Surefire reports are in `target/surefire-reports/`; the `verify` phase produces
`target/site/jacoco/index.html`.

- 1,000 concurrent transfers (32 threads) across 10 accounts leave the total balance unchanged, with no overdrafts. The audit stays consistent.
- 600 opposing transfers A↔B run with no deadlocks.
- Idempotency: replay, key reuse with a different body, per-caller scoping, 20 concurrent duplicates, and a failed request releasing its key.
- Outbox/settlement: the happy path, a relay crash before marking events (republish), duplicate injection, transient retries, permanent failures and poison messages going to the DLT, and stopping the consumer mid-stream (150 events, all settled exactly once; caught up about 1.3 s after restart in the test run).
- Security: missing or forged tokens, cross-user access, and role checks. Rate limiting: burst throttling and a test that concurrent callers can't overdraw a bucket.

GitHub Actions runs `./mvnw -B verify` on every push and pull request, on Java 21, and uploads the JaCoCo report as a build artifact (`.github/workflows/ci.yml`).

For a transfer that stays pending or reaches the dead-letter topic, see the
[settlement troubleshooting runbook](docs/settlement-troubleshooting.md).

For Redis outages and throttle signals, see the [rate-limit runbook](docs/rate-limit-operations.md).

## Load test

Run k6 against a disposable local stack. Its setup creates two funded accounts
per virtual user. For a low-rate contract check rather than a throughput test:

```bash
k6 run -e VUS=1 -e DURATION=5s -e PACE_SECONDS=0.25 load/transfers.js
```

`PACE_SECONDS` adds a per-VU delay after each transfer and a setup delay after
each deposit. Leave it unset for the unpaced load run below. Every run creates
fresh data; tear down the disposable stack when finished. Transfer thresholds
exclude setup traffic and count only responses that match the posted request; the 50-VU example is not a throughput claim. Redis throttling can
legitimately cause a test failure: check for HTTP 429 and compare
[the rate-limit counters](docs/rate-limit-operations.md) before attributing it
to the database.

```bash
k6 run -e BASE_URL=http://localhost:8080 -e VUS=50 -e DURATION=60s load/transfers.js
```
