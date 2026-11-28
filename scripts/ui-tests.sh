#!/usr/bin/env bash
# Browser tests for the operator interface (ui-tests/, Prompt 08), against an isolated Compose stack.
#
#   scripts/ui-tests.sh                          # build, start the isolated stack, run every test in Chromium
#   scripts/ui-tests.sh --browser firefox        # any pytest/pytest-playwright option is passed on
#   scripts/ui-tests.sh --no-build --browser chromium --browser-channel chrome   # use installed Google Chrome
#   scripts/ui-tests.sh --down                   # remove the isolated stack and its volumes afterwards
#
# Isolation: the stack runs as Compose project "coral-uitest" (CORAL_UI_PROJECT), with its own volumes, so the
# team's CORAL database, repair history and bank data are not touched. CORAL finds the bank container by label, so
# only one CORAL stack can run on a Docker host: stop yours first with `docker compose down` (no -v keeps its data).
# The scripted repair model is used, so the run is reproducible and needs no Gemini key. A second operator,
# "ui.reviewer", gets a random password for this run only; it is never printed. Takes about 12 minutes.
#
# Setup once: python3 -m pip install -r ui-tests/requirements.txt && python3 -m playwright install
set -euo pipefail
cd "$(dirname "$0")/.."

project=${CORAL_UI_PROJECT:-coral-uitest}
build=--build
down=false
args=()
for a in "$@"; do
  case "$a" in
    --no-build) build=--no-build ;;
    --down) down=true ;;
    *) args+=("$a") ;;
  esac
done

[[ -f .env ]] || { echo "Stop: .env is missing. Copy .env.example to .env and fill it in (README, First sign-in)." >&2; exit 1; }
others=$(docker ps --all --filter label=coral.target=bank --format '{{.Label "com.docker.compose.project"}}' | grep -vx "$project" || true)
if [[ -n "$others" ]]; then
  echo "Stop: another CORAL stack has a bank container (project: $others). CORAL deploys to the one labelled bank," >&2
  echo "so remove that stack's containers first, keeping its data:  COMPOSE_PROJECT_NAME=$others docker compose down" >&2
  exit 1
fi

export COMPOSE_PROJECT_NAME=$project CORAL_REPAIR_MODEL=scripted
echo "Starting the isolated stack '$project' (scripted repair model)…"
docker compose up -d $build >/dev/null
for _ in $(seq 1 90); do
  [[ "$(curl -s -o /dev/null -w '%{http_code}' --noproxy '*' http://127.0.0.1:8080/login)" == 200 ]] && break
  sleep 2
done
python3 scripts/release-check.py reset-bank >/dev/null   # the bank's tagged faulty release

export CORAL_UI_REVIEWER=ui.reviewer
CORAL_UI_REVIEWER_PASSWORD=$(python3 -c 'import secrets; print(secrets.token_urlsafe(18))')
export CORAL_UI_REVIEWER_PASSWORD
if ! CORAL_NEW_OPERATOR_PASSWORD=$CORAL_UI_REVIEWER_PASSWORD scripts/add-operator.sh "$CORAL_UI_REVIEWER" ui.reviewer@example.test \
    >/dev/null 2>&1; then
  # It exists from an earlier run on these volumes: start again from fresh volumes, so its password is known.
  echo "The isolated stack already has data; recreating it with fresh volumes."
  docker compose down -v >/dev/null 2>&1
  exec "$0" "$@"
fi

status=0
python3 -m pytest -c ui-tests/pytest.ini ui-tests "${args[@]}" || status=$?
if $down; then
  docker compose down -v >/dev/null
  echo "Removed the isolated stack '$project' and its volumes."
else
  echo "The isolated stack '$project' is still running. Remove it with: COMPOSE_PROJECT_NAME=$project docker compose down -v"
fi
exit $status
