#!/usr/bin/env bash
# Checks that candidate code in the validator cannot reach the running Banking System, its database, Gemini, the
# Docker host or CORAL's secrets (FR-09, D-14). It starts a container exactly as CORAL's DockerValidator does
# (no network, no mounts, no environment from CORAL, no capabilities, limited memory, CPU and processes) and probes
# from inside it. Run it from the CORAL checkout while `docker compose up` is running.
#
#   scripts/validator-isolation-check.sh            # exit status 0 when every check passes
set -uo pipefail
cd "$(dirname "$0")/.."

IMAGE=${IMAGE:-coral-validator:local}
name="coral-isolation-check-$$"
failures=0
check() { if [ "$2" = ok ]; then echo "PASS  $1"; else echo "FAIL  $1 ($2)"; failures=$((failures + 1)); fi; }

docker compose ps --status running --services 2>/dev/null | grep -qx bank || echo "Note: the bank is not running; start the stack for a meaningful check."
host_gateway=$(docker network inspect bridge --format '{{(index .IPAM.Config 0).Gateway}}' 2>/dev/null || echo 172.17.0.1)
bank_ip=$(docker inspect --format '{{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}' "$(docker compose ps -q bank 2>/dev/null)" 2>/dev/null | awk '{print $1}')
db_ip=$(docker inspect --format '{{range .NetworkSettings.Networks}}{{.IPAddress}} {{end}}' "$(docker compose ps -q bank-db 2>/dev/null)" 2>/dev/null | awk '{print $1}')

# The probe addresses are the only extra environment, so the container can try them.
docker create --name "$name" --network none --memory 1536m --memory-swap 1536m --cpus 2 --pids-limit 512 \
  --cap-drop ALL --security-opt no-new-privileges \
  -e PROBE_BANK_IP="$bank_ip" -e PROBE_DB_IP="$db_ip" -e PROBE_GATEWAY="$host_gateway" --entrypoint bash "$IMAGE" -c '
    probe() { timeout 3 bash -c "echo > /dev/tcp/$1/$2" 2>/dev/null && echo "$3: REACHABLE" || echo "$3: unreachable"; }
    probe bank 8000 bank-by-name
    probe bank-db 5432 database-by-name
    [ -n "$PROBE_BANK_IP" ] && probe "$PROBE_BANK_IP" 8000 bank-by-address
    [ -n "$PROBE_DB_IP" ] && probe "$PROBE_DB_IP" 5432 database-by-address
    probe "$PROBE_GATEWAY" 8000 docker-host
    probe generativelanguage.googleapis.com 443 gemini
    probe 8.8.8.8 53 internet
    echo "interfaces: $(tail -n +3 /proc/net/dev | cut -d: -f1 | tr -d " " | tr "\n" " ")"
    echo "secrets-in-environment: $(env | grep -cE "^(GEMINI_|CORAL_|BANK_|POSTGRES_PASSWORD)")"
    echo "docker-socket: $( [ -e /var/run/docker.sock ] && echo present || echo absent )"
    echo "bank-logs: $( [ -e /app/bank-logs ] || [ -e /var/log/bank ] && echo present || echo absent )"
    echo "user: $(id -un)"' >/dev/null
out=$(docker start --attach "$name" 2>&1)
inspect=$(docker inspect --format '{{.HostConfig.NetworkMode}}|{{.HostConfig.CapDrop}}|{{.HostConfig.Memory}}|{{.HostConfig.PidsLimit}}|{{range .Mounts}}{{.Type}}:{{.Source}}->{{.Destination}} {{end}}' "$name")
docker rm --force --volumes "$name" >/dev/null

echo "$out" | sed 's/^/      /'
IFS='|' read -r network caps memory pids mounts <<< "$inspect"
check "network mode is none" "$([ "$network" = none ] && echo ok || echo "$network")"
check "all Linux capabilities dropped" "$([ "$caps" = "[ALL]" ] && echo ok || echo "$caps")"
check "memory limited to 1536m" "$([ "$memory" = 1610612736 ] && echo ok || echo "$memory")"
check "process limit 512" "$([ "$pids" = 512 ] && echo ok || echo "$pids")"
check "no bind mounts, no docker socket, no bank volume" "$(echo "$mounts" | grep -qE 'bind:|docker.sock|bank' && echo "$mounts" || echo ok)"
for target in bank-by-name database-by-name docker-host gemini internet; do
  check "cannot reach $target" "$(echo "$out" | grep -q "^$target: unreachable" && echo ok || echo reachable)"
done
[ -n "$bank_ip" ] && check "cannot reach the bank at $bank_ip:8000" "$(echo "$out" | grep -q '^bank-by-address: unreachable' && echo ok || echo reachable)"
[ -n "$db_ip" ] && check "cannot reach its database at $db_ip:5432" "$(echo "$out" | grep -q '^database-by-address: unreachable' && echo ok || echo reachable)"
check "only the loopback interface" "$(echo "$out" | grep -q '^interfaces: lo $' && echo ok || echo "$(echo "$out" | grep '^interfaces')")"
check "no CORAL, bank or Gemini variables" "$(echo "$out" | grep -q '^secrets-in-environment: 0$' && echo ok || echo found)"
check "no Docker socket" "$(echo "$out" | grep -q '^docker-socket: absent$' && echo ok || echo present)"
check "no bank log volume" "$(echo "$out" | grep -q '^bank-logs: absent$' && echo ok || echo present)"
check "runs as a non-root user" "$(echo "$out" | grep -q '^user: validator$' && echo ok || echo root)"
echo "$failures failed check(s)"
exit $((failures > 0))
