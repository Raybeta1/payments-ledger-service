#!/usr/bin/env bash
# Disposable local Compose stack only.
set -euo pipefail
base=http://localhost:8080

token() {
  curl -fsS "$base/auth/token" -H 'Content-Type: application/json' \
    --data "$(jq -nc --arg subject "$1" --arg role "$2" '{subject:$subject,roles:[$role]}')" \
    | jq -er .token
}
user_token=$(token "demo-$(date +%s)-$$" USER)
admin_token=$(token demo-admin ADMIN)

account() {
  curl -fsS "$base/api/accounts" -H "Authorization: Bearer $user_token" \
    -H 'Content-Type: application/json' --data '{"currency":"USD"}' | jq -er .id
}
from=$(account)
to=$(account)
curl -fsS "$base/api/accounts/$from/deposits" -H "Authorization: Bearer $admin_token" \
  -H "Idempotency-Key: demo-deposit-$from" -H 'Content-Type: application/json' \
  --data '{"amount":1000}' >/dev/null

payload=$(jq -nc --arg from "$from" --arg to "$to" \
  '{fromAccountId:$from,toAccountId:$to,amount:250,currency:"USD"}')
transfer() {
  curl -fsS "$base/api/transfers" -H "Authorization: Bearer $user_token" \
    -H "Idempotency-Key: demo-transfer-$from" -H 'Content-Type: application/json' \
    --data "$payload" "$@"
}
first=$(transfer | jq -er .id)
retry=$(transfer -D /dev/stderr | jq -er .id)
test "$first" = "$retry"
for pair in "$from:750" "$to:250"; do
  curl -fsS "$base/api/accounts/${pair%:*}" -H "Authorization: Bearer $user_token" \
    | jq -e --argjson expected "${pair##*:}" '.balance == $expected'
done
curl -fsS "$base/api/admin/ledger/verify" -H "Authorization: Bearer $admin_token" \
  | jq -e '.consistent == true'
