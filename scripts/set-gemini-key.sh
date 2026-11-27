#!/usr/bin/env bash
# Saves CORAL's Gemini settings in the private .env, then checks them end to end:
#   1. writes GEMINI_API_KEY and GEMINI_MODEL into .env, keeping every other line (.env must be ignored by Git);
#   2. validates Compose without printing the resolved configuration, which would show secrets;
#   3. starts or recreates the coral container and checks that it received both settings;
#   4. sends one short request with synthetic text to the model, from inside the coral container.
#
#   scripts/set-gemini-key.sh --model gemini-3.8-flash                    # key typed at a hidden prompt
#   scripts/set-gemini-key.sh --model gemini-3.8-flash --from-clipboard   # key copied from Google AI Studio (macOS)
#   scripts/set-gemini-key.sh --check-only                                # keep .env as it is; run steps 2-4
#
# The key never appears on screen, on a command line, in shell history or in this script's output. With
# --from-clipboard the clipboard is cleared after reading. Run it from anywhere inside the CORAL checkout.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."

model=""
from_clipboard=false
check_only=false
while [[ $# -gt 0 ]]; do
  case "$1" in
    --model) model=${2:-}; shift 2 ;;
    --from-clipboard) from_clipboard=true; shift ;;
    --check-only) check_only=true; shift ;;
    *) echo "Usage: $0 --model NAME [--from-clipboard] | --check-only" >&2; exit 2 ;;
  esac
done

[[ -f compose.yaml ]] || { echo "Stop: compose.yaml not found; run this inside the CORAL checkout." >&2; exit 1; }
if ! git check-ignore -q .env; then
  echo "Stop: Git does not ignore .env in this checkout, so the key could be committed." >&2
  exit 1
fi
if git ls-files --error-unmatch .env >/dev/null 2>&1; then
  echo "Stop: .env is tracked by Git. Remove it from the index first (git rm --cached .env)." >&2
  exit 1
fi
echo "Git ignores .env."
if [[ ! -f .env ]]; then
  cp .env.example .env
  echo "Created .env from .env.example."
fi

# The current value of NAME in .env. Used only to test or compare values, never to print a secret.
env_value() { sed -n "s/^$1=//p" .env | tail -1 | sed -e "s/^['\"]//" -e "s/['\"]$//"; }

# Replaces or adds NAME=VALUE in .env and keeps every other line. The value reaches awk through its environment,
# not its command line. The temporary copy is private (umask 077) and removed on exit.
tmp=$(mktemp "${TMPDIR:-/tmp}/coral-env.XXXXXX")
trap 'rm -f "$tmp"' EXIT
set_line() {
  NAME="$1" VALUE="$2" awk '
    BEGIN { name = ENVIRON["NAME"]; value = ENVIRON["VALUE"]; done = 0 }
    index($0, name "=") == 1 { if (!done) print name "=" value; done = 1; next }
    { print }
    END { if (!done) print name "=" value }' .env > "$tmp"
  cat "$tmp" > .env
  : > "$tmp"
}
sha256() { if command -v shasum >/dev/null; then shasum -a 256; else sha256sum; fi | cut -d' ' -f1; }

if ! $check_only; then
  [[ -n "$model" ]] || { echo "Name the model, for example: --model gemini-3.8-flash" >&2; exit 2; }
  [[ "$model" =~ ^[A-Za-z0-9._-]+$ ]] || { echo "Stop: '$model' is not a valid model name." >&2; exit 2; }
  if $from_clipboard; then
    key=$(pbpaste)
    pbcopy </dev/null
  else
    read -rsp "Gemini API key (input hidden): " key
    echo
  fi
  key=$(printf '%s' "$key" | tr -d '[:space:]')
  if [[ ! "$key" =~ ^[A-Za-z0-9._-]{20,200}$ ]]; then
    echo "Stop: that does not look like an API key. Nothing was saved." >&2
    exit 1
  fi
  set_line GEMINI_API_KEY "$key"
  set_line GEMINI_MODEL "$model"
  echo ".env: GEMINI_API_KEY saved (${#key} characters, not shown); GEMINI_MODEL=$model."
  unset key
fi

[[ -n "$(env_value GEMINI_API_KEY)" ]] || { echo "Stop: GEMINI_API_KEY is empty in .env." >&2; exit 1; }
[[ -n "$(env_value GEMINI_MODEL)" ]] || { echo "Stop: GEMINI_MODEL is empty in .env." >&2; exit 1; }
if [[ -z "$(env_value BANK_DB_PASSWORD)" ]]; then
  set_line BANK_DB_PASSWORD "$(LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c 24 || true)"
  echo ".env: BANK_DB_PASSWORD was empty, and Compose requires it, so a random one was generated (not shown)."
fi

echo "Checking Compose..."
docker compose config --quiet
echo "Compose configuration is valid (resolved values not shown)."

echo "Starting coral with the new settings (the first build can take a few minutes)..."
if ! docker compose up -d coral >"$tmp" 2>&1; then
  tail -20 "$tmp"
  exit 1
fi
for _ in $(seq 1 30); do
  docker compose ps --status running --services 2>/dev/null | grep -qx coral && break
  sleep 1
done

expected=$(printf '%s' "$(env_value GEMINI_API_KEY)" | sha256)
docker compose exec -T -e EXPECTED_DIGEST="$expected" coral sh -s <<'IN_CONTAINER'
set -u
redact() {
  awk 'BEGIN { k = ENVIRON["GEMINI_API_KEY"] }
       { if (k != "") while ((i = index($0, k)) > 0) $0 = substr($0, 1, i - 1) "[redacted]" substr($0, i + length(k)); print }' |
    sed -E 's/AIza[0-9A-Za-z_-]{30,}/[redacted]/g'
}
field() { grep -o "\"$1\": *\"[^\"]*\"" "$2" | head -1 | sed 's/^[^:]*: *"//; s/"$//'; }

if [ -z "${GEMINI_API_KEY:-}" ]; then echo "coral: GEMINI_API_KEY is missing"; exit 1; fi
if [ -z "${GEMINI_MODEL:-}" ]; then echo "coral: GEMINI_MODEL is missing"; exit 1; fi
digest=$(printf '%s' "$GEMINI_API_KEY" | sha256sum | cut -d' ' -f1)
if [ "$digest" = "$EXPECTED_DIGEST" ]; then same="matches .env"; else same="DIFFERS from .env"; fi
echo "coral: GEMINI_API_KEY is set (${#GEMINI_API_KEY} characters, $same); GEMINI_MODEL=$GEMINI_MODEL"
[ "$digest" = "$EXPECTED_DIGEST" ] || exit 1

reply=/tmp/coral-gemini-check.json
body='{"contents":[{"role":"user","parts":[{"text":"Synthetic connectivity check for a test system. Reply with the single word READY."}]}],"generationConfig":{"maxOutputTokens":256}}'
code=$(printf 'x-goog-api-key: %s\n' "$GEMINI_API_KEY" |
  curl -sS -m 60 -o "$reply" -w '%{http_code}' -H @- -H 'Content-Type: application/json' --data "$body" \
    "https://generativelanguage.googleapis.com/v1beta/models/${GEMINI_MODEL}:generateContent" 2>/tmp/coral-gemini-check.err) || true
if [ "$code" = "200" ]; then
  text=$(field text "$reply" | cut -c1-80)
  echo "Gemini: HTTP 200 from model ${GEMINI_MODEL} (version $(field modelVersion "$reply")); reply: \"${text:-no text, finishReason $(field finishReason "$reply")}\""
  rm -f "$reply" /tmp/coral-gemini-check.err
  exit 0
fi
if [ -s "$reply" ]; then
  echo "Gemini: HTTP $code $(field status "$reply"): $(field message "$reply" | cut -c1-300)" | redact
else
  echo "Gemini: no HTTP reply (${code:-000}): $(head -c 300 /tmp/coral-gemini-check.err)" | redact
fi
rm -f "$reply" /tmp/coral-gemini-check.err
exit 1
IN_CONTAINER
