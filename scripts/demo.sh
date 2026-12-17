#!/usr/bin/env bash
# End-to-end tour of the API against `docker compose up`.
# Requires: curl, python3 (or set PYTHON=python).
set -euo pipefail

API="${API:-http://localhost:18080}"
IDP="${IDP:-http://localhost:18090/default/token}"
PY="${PYTHON:-python3}"

token() {
  curl -fsS -X POST "$IDP" \
    -d grant_type=client_credentials -d client_id="$1" -d client_secret=demo \
    | field access_token
}

field() { "$PY" -c "import sys, json; print(json.load(sys.stdin)['$1'])"; }

post() { # token path json
  curl -fsS -X POST "$API$2" -H "Authorization: Bearer $1" \
    -H "Content-Type: application/json" -H "Idempotency-Key: $(uuid)" -d "$3"
}

get() { curl -fsS "$API$2" -H "Authorization: Bearer $1"; }

uuid() { "$PY" -c "import uuid; print(uuid.uuid4())"; }

step() { printf '\n==> %s\n' "$*"; }

ALICE=$(token alice)
BOB=$(token bob)
OPERATOR=$(token operator)

step "Alice and Bob open BRL wallets"
A=$(post "$ALICE" /v1/accounts '{"currency":"BRL"}' | field id)
B=$(post "$BOB" /v1/accounts '{"currency":"BRL"}' | field id)
echo "alice=$A bob=$B"

step "Operator deposits R\$ 100.00 into Alice's wallet"
post "$OPERATOR" /v1/deposits "{\"accountId\":\"$A\",\"amount\":10000,\"currency\":\"BRL\",\"description\":\"pix in\"}" > /dev/null

step "Alice sends R\$ 25.00 to Bob"
T=$(post "$ALICE" /v1/transfers "{\"sourceAccountId\":\"$A\",\"destinationAccountId\":\"$B\",\"amount\":2500,\"currency\":\"BRL\",\"description\":\"lunch\"}" | field id)

step "A retry with the same Idempotency-Key replays instead of paying twice"
KEY=$(uuid)
for attempt in 1 2; do
  curl -fsS -o /dev/null -D - -X POST "$API/v1/transfers" -H "Authorization: Bearer $ALICE" \
    -H "Content-Type: application/json" -H "Idempotency-Key: $KEY" \
    -d "{\"sourceAccountId\":\"$A\",\"destinationAccountId\":\"$B\",\"amount\":100,\"currency\":\"BRL\"}" \
    | grep -iE '^(HTTP|idempotent-replayed)' || true
done

step "Operator places a R\$ 30.00 hold on Alice for Bob, then captures R\$ 20.00"
H=$(post "$OPERATOR" /v1/holds "{\"accountId\":\"$A\",\"destinationAccountId\":\"$B\",\"amount\":3000,\"currency\":\"BRL\"}" | field id)
post "$OPERATOR" "/v1/holds/$H/capture" '{"amount":2000}' | field status

step "Operator reverses the lunch transfer"
post "$OPERATOR" "/v1/transactions/$T/reversal" '{"reason":"customer dispute"}' | field type

step "Final balances (expected: alice 7900, bob 2100)"
A_BALANCE=$(get "$ALICE" "/v1/accounts/$A" | field balance)
B_BALANCE=$(get "$BOB" "/v1/accounts/$B" | field balance)
echo "alice: $A_BALANCE"
echo "bob:   $B_BALANCE"

step "Alice's statement, newest first"
get "$ALICE" "/v1/accounts/$A/entries?limit=10" | "$PY" -c "
import sys, json
for e in json.load(sys.stdin)['items']:
    print(f\"{e['type']:<13} {e['amount']:>7} -> {e['balanceAfter']:>7}  {e['description'] or ''}\")"

# CI runs this script too, so a wrong balance must fail it.
if [ "$A_BALANCE" != 7900 ] || [ "$B_BALANCE" != 2100 ]; then
  echo "Unexpected balances" >&2
  exit 1
fi
