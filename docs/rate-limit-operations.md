# Rate limiting during Redis trouble

Traffic above the configured allowance returns HTTP 429 with a whole-second
`Retry-After` and `X-RateLimit-Remaining`. A Redis failure is different: the
application has not made an allowance decision.

- With `ledger.rate-limit.fail-open=true` (the default), requests continue
  without a rate-limit decision. Watch the application warning and Redis
  availability; the rejection counter does not increase for bypassed requests.
- With `ledger.rate-limit.fail-open=false`, the application returns HTTP 503
  instead, with a `rate-limiter-unavailable` problem response. It does not attach the throttle retry header or process the request.

Use `ledger_ratelimit_rejected_total` on `/actuator/prometheus` to count actual
bucket denials, not Redis errors. The separate
`ledger_ratelimit_unavailable_total` counts failed allowance checks under
both availability policies; it does not include ordinary 429 responses. In a local Compose stack,
`docker compose logs app redis` helps separate Redis connectivity problems from
normal throttling. Application warnings give the failure class and configured
policy without logging raw Redis command arguments or principal keys. After restoring Redis, check an ordinary authenticated
request for `X-RateLimit-Remaining` before calling limiter recovery complete.

A partially populated or malformed token-bucket hash is also an availability
failure, not a fresh bucket. The script preserves its existing contents instead
of granting a new burst. An invalid script reply is not reported as HTTP 429.
Inspect the affected Redis state and operational configuration before repairing
it; deleting bucket keys grants fresh allowance and should not be used as a
routine recovery shortcut. The configured fail-open or fail-closed policy
continues to apply to these failures.
