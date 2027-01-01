# Retrying a payment safely

Generate one idempotency key for each logical transfer or deposit. Record the key
with the caller, request payload and target before sending the first request.
Both write routes share a key namespace per caller. A deposit key also covers
the destination account, not just the amount.

| Response or symptom | What the client should do |
|---|---|
| Timeout or connection loss | Retry with the original caller, key and request. A missing response does not prove that nothing posted. |
| HTTP 201 with `Idempotent-Replayed: true` | Reuse the returned transfer ID. This is the original response, not a new posting. |
| Unexpected HTTP 500 | The outcome may be unknown. Retain the original key and payload, investigate if the error persists, and do not create a replacement payment merely to check the result. |
| HTTP 409 concurrent update conflict | Back off and send the same request with the same key. |
| HTTP 503 from a fail-closed rate limiter | The request did not reach the ledger. Back off, then retry with the same key and payload. |
| HTTP 429 | Wait for `Retry-After` before trying the same request again. |
| HTTP 422, `idempotency-key-reused` | Do not retry a modified payload with that key. Reconcile the original logical operation. |
| HTTP 422, `balance-limit-exceeded` | The posting was rejected. Retrying unchanged will not help while the balances are at the same limits. |
| HTTP 422, `insufficient-funds` | The posting did not complete. The failed transaction released the key; retry only if the same operation is still intended. |

### Stored receipt integrity

Newly committed responses include a SHA-256 digest bound to the caller, key,
request hash, HTTP status and exact response bytes. This detects accidental
corruption and swapped receipts, not malicious alteration by someone with
database write access. The migration leaves historical digests unset; replay
still validates the request, original posting status, financial fields and
durable transfer record, without changing the receipt. A historical receipt
without a digest cannot prove original identity if replaced with an otherwise
identical valid posting.

A receipt rejected by those checks returns HTTP 500 with problem type
`idempotency-response-unavailable`. Keep the key and investigate the durable
posting; never remove the idempotency row to make the replay succeed. The
`ledger.idempotency.replay.integrity.failures` counter records these rejected
replays separately from `ledger.idempotency.replays`. Operators should
investigate increases even when the corresponding ledger balances reconcile.

For current settlement status, read `GET /api/transfers/{id}`. A replay can
still show `POSTED` even after the current state has changed to `SETTLED`.
Avoid submitting another payment to check whether the first one settled.

Treat the full problem type as part of the response contract. The same HTTP
status (for example 422) can require different client behavior.

### Receipt storage inspection

Administrators can read `GET /api/admin/ledger/idempotency` to inspect all
committed response rows without replaying a request or exposing its keys,
hashes, or bodies. The report categorizes each row once: incomplete (missing
body or unexpected status), digest mismatch, invalid receipt shape, readable
legacy receipt without a digest, or verified digest plus readable receipt.
`storageConsistent` requires all three error categories to be zero. A positive
`legacyReadable` count is not proof of integrity: historical rows lack a
digest. This is a storage diagnostic, not verification of the original request,
durable transfer, or settlement status. Those are separate checks. The scan
reads the entire retained idempotency table; run it as an operational diagnostic,
not on every client request.
