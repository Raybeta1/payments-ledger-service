#!/usr/bin/env bash
# Disposable local Compose stack only.
set -euo pipefail
base=http://127.0.0.1:8080

for tool in curl jq; do
  command -v "$tool" >/dev/null || { printf 'Required command missing: %s\n' "$tool" >&2; exit 1; }
done

request() {
  curl --noproxy '*' --connect-timeout 3 --max-time 10 -fsS "$@"
}

# Fail before writing demo records when the service is not ready.
if ! request "$base/actuator/health" | jq -e '.status == "UP"' >/dev/null; then
  printf 'Ledger not ready at %s. Check docker compose logs app.\n' "$base" >&2
  exit 1
fi

token() {
  request "$base/auth/token" -H 'Content-Type: application/json' \
    --data "$(jq -nc --arg subject "$1" --arg role "$2" '{subject:$subject,roles:[$role]}')" \
    | jq -er .token
}
user_token=$(token "demo-$(date +%s)-$$" USER)
admin_token=$(token demo-admin ADMIN)

account() {
  request "$base/api/accounts" -H "Authorization: Bearer $user_token" \
    -H 'Content-Type: application/json' --data '{"currency":"USD"}' | jq -er .id
}
from=$(account)
to=$(account)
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
first=$(transfer | jq -er .id)
retry=$(transfer -D /dev/stderr | jq -er .id)
test "$first" = "$retry"
for pair in "$from:750" "$to:250"; do
  request "$base/api/accounts/${pair%:*}" -H "Authorization: Bearer $user_token" \
    | jq -e --argjson expected "${pair##*:}" '.balance == $expected'
done
request "$base/api/admin/ledger/verify" -H "Authorization: Bearer $admin_token" \
  | jq -e '.consistent == true'
