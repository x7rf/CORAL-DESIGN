#!/usr/bin/env bash
# Sends one repeatable request to the Banking System and prints what it sent.
#
#   scripts/trigger-fault.sh s1        known fault: December statement (STATEMENT_MONTH_ROLLOVER)
#   scripts/trigger-fault.sh s2        known fault, money class: transfer fee of SAR 100.00 (TRANSFER_FEE_DIVISION)
#   scripts/trigger-fault.sh s3        unhandled error outside the catalogue: top-customers report (Unmatched)
#   scripts/trigger-fault.sh ordinary  a normal November statement: one INFO log line, no cycle
#
# Signs in as the demo administrator from .env (BANK_DEMO_ADMIN_EMAIL, BANK_DEMO_ADMIN_PASSWORD) or the
# environment. BANK_URL defaults to http://127.0.0.1:8000. ACCOUNT defaults to the seeded account 40000000000001.
set -euo pipefail

BANK_URL=${BANK_URL:-http://127.0.0.1:8000}
ACCOUNT=${ACCOUNT:-40000000000001}
scenario=${1:-}

from_env_file() {
  [[ -f .env ]] || return 0
  sed -n "s/^$1=//p" .env | tail -1 | sed -e "s/^['\"]//" -e "s/['\"]$//"
}
EMAIL=${BANK_DEMO_ADMIN_EMAIL:-$(from_env_file BANK_DEMO_ADMIN_EMAIL)}
PASSWORD=${BANK_DEMO_ADMIN_PASSWORD:-$(from_env_file BANK_DEMO_ADMIN_PASSWORD)}

case "$scenario" in s1|s2|s3|ordinary) ;; *) echo "Usage: $0 s1|s2|s3|ordinary" >&2; exit 2 ;; esac
if [[ -z "$EMAIL" || -z "$PASSWORD" ]]; then
  echo "Set BANK_DEMO_ADMIN_EMAIL and BANK_DEMO_ADMIN_PASSWORD in .env first." >&2
  exit 2
fi

jar=$(mktemp)
trap 'rm -f "$jar"' EXIT
get() { curl -sS -c "$jar" -b "$jar" "$@"; }

token=$(get "$BANK_URL/login/" | sed -n 's/.*name="_csrf" value="\([^"]*\)".*/\1/p' | head -1)
landing=$(printf '%s' "$PASSWORD" | get -o /dev/null -w '%{redirect_url}' --data-urlencode "email=$EMAIL" \
  --data-urlencode "password@-" --data-urlencode "_csrf=$token" "$BANK_URL/login/")
if [[ "$landing" != "$BANK_URL/" ]]; then
  echo "Sign-in to the bank failed (redirected to ${landing:-nothing}). Check the demo administrator in .env." >&2
  exit 1
fi

account_id=$(get "$BANK_URL/accounts/?q=$ACCOUNT" | sed -n 's|.*href="/accounts/\([0-9][0-9]*\)/".*|\1|p' | head -1)
case "$scenario" in
  s1) path="/accounts/$account_id/statements/2026-12/" ;;
  s2) path="/transfers/fee/?amount=100.00" ;;
  s3) path="/reports/top-customers/" ;;
  ordinary) path="/accounts/$account_id/statements/2026-11/" ;;
esac
if [[ "$scenario" != s2 && "$scenario" != s3 && -z "$account_id" ]]; then
  echo "Account $ACCOUNT was not found in the bank." >&2
  exit 1
fi

sent=$(date -u +%Y-%m-%dT%H:%M:%SZ)
status=$(get -o /dev/null -w '%{http_code}' "$BANK_URL$path")
echo "$scenario: GET $path -> HTTP $status (sent $sent)"
