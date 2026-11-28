#!/usr/bin/env bash
# Adds another CORAL operator to the running Compose stack (the first one comes from .env at first start).
#
#   scripts/add-operator.sh sara.ops sara@example.test     # password typed at a hidden prompt, twice
#   CORAL_NEW_OPERATOR_PASSWORD=... scripts/add-operator.sh test.reviewer   # for scripts (ui-tests use this)
#
# The password is read without echo and passed to the container as an environment variable, so it never appears
# on a command line, in shell history or in this script's output. CORAL stores only its BCrypt hash (NFR-04).
# The command runs beside CORAL without starting a second web app or worker. It honours COMPOSE_PROJECT_NAME.
set -euo pipefail
cd "$(dirname "$0")/.."

if [[ $# -lt 1 || $# -gt 2 ]]; then
  echo "Usage: $0 <username> [email]" >&2
  exit 2
fi
if [[ -z "${CORAL_NEW_OPERATOR_PASSWORD:-}" ]]; then
  read -r -s -p "Password for $1 (at least 12 characters): " CORAL_NEW_OPERATOR_PASSWORD; echo
  read -r -s -p "Repeat it: " again; echo
  [[ "$CORAL_NEW_OPERATOR_PASSWORD" == "$again" ]] || { echo "The two passwords differ; nothing was changed." >&2; exit 1; }
fi
export CORAL_NEW_OPERATOR_PASSWORD
docker compose exec -T -e CORAL_NEW_OPERATOR_PASSWORD coral \
  java -cp /app/coral.jar -Dloader.main=coral.auth.AddOperator org.springframework.boot.loader.launch.PropertiesLauncher "$@"
