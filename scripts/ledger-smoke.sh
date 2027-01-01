#!/usr/bin/env bash
# Disposable local Compose stack only.
set -euo pipefail
base=http://127.0.0.1:8080
wait_ready=false
wait_settlement=false
for option in "$@"; do
  case "$option" in
    --wait-ready) wait_ready=true ;;
    --wait-settlement) wait_settlement=true ;;
    *) printf 'Usage: bash scripts/ledger-smoke.sh [--wait-ready] [--wait-settlement]\n' >&2; exit 2 ;;
  esac
done

for tool in curl jq; do
  command -v "$tool" >/dev/null || { printf 'Required command missing: %s\n' "$tool" >&2; exit 1; }
done

request() {
  curl -q --noproxy '*' --connect-timeout 3 --max-time 10 -fsS "$@"
}

# Fail before writing demo records when the service is not ready.
ready() {
  request "$base/actuator/health" 2>/dev/null | jq -e '.status == "UP"' >/dev/null
}

wait_until_ready() {
  local attempts=1
  if "$wait_ready"; then
    attempts=30
  fi
  for ((attempt = 1; attempt <= attempts; attempt++)); do
    if ready; then
      return 0
    fi
    if ((attempt < attempts)); then
      sleep 2
    fi
  done
  return 1
}

if ! wait_until_ready; then
  printf 'Ledger not ready at %s. Check docker compose logs app.\n' "$base" >&2
  exit 1
fi

token() {
  request "$base/auth/token" -H 'Content-Type: application/json' \
    --data "$(jq -nc --arg subject "$1" --arg role "$2" '{subject:$subject,roles:[$role]}')" \
    | jq -er '.token | strings | select(test("^[A-Za-z0-9_.-]+$"))'
}
if ! user_token=$(token "demo-$(date +%s)-$$" USER) || ! admin_token=$(token demo-admin ADMIN); then
  printf 'Development token endpoint did not return usable tokens.\n' >&2
  exit 1
fi

account() {
  request "$base/api/accounts" -H "Authorization: Bearer $user_token" \
    -H 'Content-Type: application/json' --data '{"currency":"USD"}' | jq -er '.id | strings | select(test("^[A-Za-z0-9_-]+$"))'
}
if ! from=$(account) || ! to=$(account); then
  printf 'Account creation did not return a usable account ID.\n' >&2
  exit 1
fi
if [[ "$from" == "$to" ]]; then
  printf 'Account creation returned the same ID twice; no funds were deposited.\n' >&2
  exit 1
fi
request "$base/api/accounts/$from/deposits" -H "Authorization: Bearer $admin_token" \
  -H "Idempotency-Key: demo-deposit-$from" -H 'Content-Type: application/json' \
  --data '{"amount":1000}' >/dev/null

payload=$(jq -nc --arg from "$from" --arg to "$to" \
  '{fromAccountId:$from,toAccountId:$to,amount:250,currency:"USD"}')
transfer() {
  request "$base/api/transfers" -H "Authorization: Bearer $user_token" \
    -H "Idempotency-Key: demo-transfer-$from" -H 'Content-Type: application/json' \
    --data "$payload" "$@"
}
tmp_headers=$(mktemp)
trap 'rm -f "$tmp_headers"' EXIT

assert_replayed() {
  if ! tr -d '\r' < "$tmp_headers" | grep -ixE "Idempotent-Replayed:[[:space:]]*$1[[:space:]]*" >/dev/null; then
    printf 'Expected Idempotent-Replayed: %s\n' "$1" >&2
    exit 1
  fi
}

if ! first=$(transfer -D "$tmp_headers" | jq -er '.id | strings | select(length > 0 and (test("[^A-Za-z0-9_-]") | not))'); then
  printf 'First transfer did not return a usable transfer ID.\n' >&2
  exit 1
fi
assert_replayed false
if ! retry=$(transfer -D "$tmp_headers" | jq -er '.id | strings | select(length > 0 and (test("[^A-Za-z0-9_-]") | not))'); then
  printf 'Retry did not return a usable transfer ID.\n' >&2
  exit 1
fi
assert_replayed true
if [[ "$first" != "$retry" ]]; then
  printf 'Retry returned a different transfer ID.\n' >&2
  exit 1
fi
for pair in "$from:750" "$to:250"; do
  if ! request "$base/api/accounts/${pair%:*}" -H "Authorization: Bearer $user_token" \
    | jq -e --argjson expected "${pair##*:}" '.balance == $expected' >/dev/null; then
    printf 'Balance check failed for account %s (expected %s minor units).\n' "${pair%:*}" "${pair##*:}" >&2
    exit 1
  fi
done

assert_entry() {
  if ! request "$base/api/accounts/$1/entries?limit=1" -H "Authorization: Bearer $user_token" \
    | jq -e --arg transfer "$first" --arg direction "$2" \
        'length == 1 and .[0].transferId == $transfer and .[0].direction == $direction and .[0].amount == 250' \
        >/dev/null; then
    printf '%s posting check failed for account %s.\n' "$2" "$1" >&2
    exit 1
  fi
}

assert_entry "$from" DEBIT
assert_entry "$to" CREDIT
if ! request "$base/api/admin/ledger/verify" -H "Authorization: Bearer $admin_token" \
  | jq -e '.consistent == true' >/dev/null; then
  printf 'Ledger audit failed. Inspect /api/admin/ledger/verify locally.\n' >&2
  exit 1
fi
if ! request "$base/api/admin/ledger/outbox" -H "Authorization: Bearer $admin_token" \
  | jq -e '.recordsConsistent == true and
        (.pending | numbers) >= 0 and (.published | numbers) >= 0
        and .payloadMismatches == 0
        and (.pending + .published) >= 2' >/dev/null; then
  printf 'Outbox record audit failed. Inspect /api/admin/ledger/outbox locally.\n' >&2
  exit 1
fi
if ! request "$base/api/admin/ledger/idempotency" -H "Authorization: Bearer $admin_token" \
  | jq -e '.storageConsistent == true and .incomplete == 0
        and .digestMismatches == 0 and .invalidReceipts == 0
        and (.verifiedDigests | numbers) >= 2
        and (.legacyReadable | numbers) >= 0
        and (.total | numbers) == (.verifiedDigests + .legacyReadable)' >/dev/null; then
  printf 'Idempotency receipt audit failed. Inspect /api/admin/ledger/idempotency locally.\n' >&2
  exit 1
fi
if "$wait_settlement"; then
  status=POSTED
  for ((attempt = 1; attempt <= 30; attempt++)); do
    if ! status=$(request "$base/api/transfers/$first" -H "Authorization: Bearer $user_token" \
      | jq -er --arg id "$first" 'select(.id == $id) | .status | strings'); then
      printf 'Could not read settlement status for transfer %s.\n' "$first" >&2
      exit 1
    fi
    case "$status" in
      SETTLED) break ;;
      SETTLEMENT_FAILED)
        printf 'Settlement failed for transfer %s.\n' "$first" >&2
        exit 1
        ;;
      POSTED) ;;
      *) printf 'Unexpected settlement status for transfer %s.\n' "$first" >&2; exit 1 ;;
    esac
    if ((attempt < 30)); then
      sleep 2
    fi
  done
  if [[ "$status" != SETTLED ]]; then
    printf 'Timed out waiting for settlement of transfer %s.\n' "$first" >&2
    exit 1
  fi
  if ! request "$base/api/admin/ledger/settlements" -H "Authorization: Bearer $admin_token" \
    | jq -e '.recordsConsistent == true and (.settled | numbers) > 0 and .pendingWithProcessedMarkers == 0' >/dev/null; then
    printf 'Settlement record audit failed. Inspect /api/admin/ledger/settlements locally.\n' >&2
    exit 1
  fi
  printf 'Transfer %s settled.\n' "$first"
fi
printf 'Ledger smoke passed for transfer %s: replay, balances, postings and audit verified.\n' "$first"
