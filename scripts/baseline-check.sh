#!/usr/bin/env bash
# Baseline check for a known problem type (FR-07, D-01), the check the validator will run before asking for a patch:
#   1. the bank's own regression suite passes on the current code;
#   2. the problem type's targeted test from the catalogue fails, for the expected reason.
#
#   scripts/baseline-check.sh [TestName] [expected failure text]
#   (defaults: StatementMonthRolloverTest, "Invalid value for MonthOfYear (valid values 1 - 12): 13")
#
# Needs Docker (for a throwaway PostgreSQL 16 that the suite's integration test uses) and a JDK 21.
# Everything runs on a temporary copy of bank/; the repository is not changed. Exit status 0 means the fault is reproduced.
set -euo pipefail
cd "$(dirname "$0")/.."

TEST=${1:-StatementMonthRolloverTest}
EXPECT=${2:-"Invalid value for MonthOfYear (valid values 1 - 12): 13"}
[[ -f "catalogue/tests/$TEST.java" ]] || { echo "No targeted test catalogue/tests/$TEST.java" >&2; exit 2; }

work=$(mktemp -d)
pg="coral-baseline-pg-$$"
cleanup() { docker rm -f "$pg" >/dev/null 2>&1 || true; rm -rf "$work"; }
trap cleanup EXIT

echo "Starting a throwaway PostgreSQL 16 for the suite..."
password=$(LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c 24 || true)
docker run -d --name "$pg" -e POSTGRES_DB=bank_test -e POSTGRES_USER=bank -e POSTGRES_PASSWORD="$password" \
  -p 127.0.0.1::5432 postgres:16 >/dev/null
for _ in $(seq 1 60); do docker exec "$pg" pg_isready -U bank -d bank_test >/dev/null 2>&1 && break; sleep 1; done
port=$(docker port "$pg" 5432/tcp | head -1 | sed 's/.*://')

cp -R bank "$work/bank"
rm -rf "$work/bank/target"
summary() { grep -E "^\[(INFO|ERROR|WARNING)\] Tests run: [0-9]+, Failures: [0-9]+, Errors: [0-9]+, Skipped: [0-9]+$" "$1" | tail -1 | sed 's/^\[[A-Z]*\] //'; }

echo "1/2 Running the bank's regression suite on the current code..."
if (cd "$work/bank" && BANK_TEST_JDBC_URL="jdbc:postgresql://127.0.0.1:$port/bank_test" BANK_TEST_POSTGRES_USER=bank \
    BANK_TEST_POSTGRES_PASSWORD="$password" ./mvnw -B test >"$work/suite.log" 2>&1); then suite=pass; else suite=fail; fi
suite_counts=$(summary "$work/suite.log")
echo "    Regression suite: $([[ $suite == pass ]] && echo PASS || echo FAIL) ($suite_counts)"
grep -h "Tests run" "$work"/bank/target/surefire-reports/*.txt 2>/dev/null | sed 's/^/      /' || true

echo "2/2 Adding the targeted test $TEST from the catalogue..."
cp "catalogue/tests/$TEST.java" "$work/bank/src/test/java/bank/admin/"
if (cd "$work/bank" && ./mvnw -B test -Dtest="$TEST" -Dsurefire.failIfNoSpecifiedTests=false >"$work/targeted.log" 2>&1); then
  targeted=pass; else targeted=fail; fi
report="$work/bank/target/surefire-reports/bank.admin.$TEST.txt"
reason=$(grep -m1 -E "^[a-zA-Z.]+(Exception|Error)" "$report" 2>/dev/null || true)
echo "    Targeted test: $([[ $targeted == pass ]] && echo PASSES || echo FAILS) ($(summary "$work/targeted.log"))"
[[ -n "$reason" ]] && echo "      $reason"

if [[ $suite == pass && $suite_counts == *"Skipped: 0" && $targeted == fail ]] && grep -qF "$EXPECT" "$report"; then
  echo "Baseline: OK. The suite passes and $TEST fails for the expected reason, so the fault is reproduced."
  exit 0
fi
[[ $suite == pass ]] || { echo "Baseline: FAILED. The regression suite does not pass:"; tail -40 "$work/suite.log"; }
[[ $suite_counts == *"Skipped: 0" ]] || echo "Baseline: FAILED. Some suite tests were skipped (is the database reachable?)."
[[ $targeted == fail ]] || echo "Baseline: FAILED. $TEST passes, so the fault cannot be reproduced on this code."
[[ $targeted == fail ]] && ! grep -qF "$EXPECT" "$report" && echo "Baseline: FAILED. $TEST failed for another reason than: $EXPECT"
exit 1
