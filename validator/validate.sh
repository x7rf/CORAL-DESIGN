#!/bin/bash
# Trusted validation harness: one baseline or candidate run (FR-07, FR-09, FR-10, D-01, D-13, D-21).
# CORAL starts this image with no network, no mounts and limited memory, CPU and processes, copies the job into
# /work/input, waits, and copies /work/output back:
#   input/source/          a clean copy of the target revision (pom.xml, mvnw, .mvn, src)
#   input/candidate.diff   the candidate patch; absent for a baseline
#   input/catalog/*.java   the problem type's targeted test; absent for Unmatched
#   output/summary.properties   patch, changed, protected, catalog_test, build, detail
#   output/build.log, output/reports/TEST-*.xml
# The build uses this image's Maven and dependency cache, offline, never the copy's own wrapper.
set -u
IN=/work/input
OUT=/work/output
JOB="$HOME/job"
mkdir -p "$OUT/reports"
: > "$OUT/summary.properties"
put() { printf '%s=%s\n' "$1" "$2" >> "$OUT/summary.properties"; }
oneline() { tr '\n\r\t' '   ' | cut -c1-2000; }
manifest() { find . -type f -not -path './target/*' -print0 | sort -z | xargs -0 sha256sum; }

cp -R "$IN/source" "$JOB"
cd "$JOB" || exit 2
manifest > /tmp/manifest.before

# 1. Apply the candidate, then check from checksums that only application source changed (D-13).
if [ -f "$IN/candidate.diff" ]; then
  echo "Applying the candidate patch"
  if ! java /opt/validator/ApplyPatch.java "$IN/candidate.diff" "$JOB" > /tmp/apply.log 2>&1; then
    put patch NOT_APPLIED
    put detail "$(grep -v "^Picked up " /tmp/apply.log | oneline)"
    exit 0
  fi
  manifest > /tmp/manifest.after
  changed=$(diff /tmp/manifest.before /tmp/manifest.after | sed -n 's/^[<>] [0-9a-f]*  \.\///p' | sort -u)
  if [ -z "$changed" ]; then
    put patch EMPTY
    put detail "the patch changes no file"
    exit 0
  fi
  put patch APPLIED
  put changed "$(echo $changed)"
  for f in $changed; do
    case "$f" in
      src/main/java/*.java) ;;
      *) put protected CHANGED; put detail "protected file changed: $f"; exit 0 ;;
    esac
  done
else
  put patch NONE
fi
put protected INTACT

# 2. Add the targeted test after the protected-file check, so a patch can never change it (D-01).
for test in "$IN"/catalog/*.java; do
  [ -f "$test" ] || continue
  package=$(sed -n 's/^package \([A-Za-z0-9_.]*\);.*/\1/p' "$test" | head -1)
  mkdir -p "src/test/java/${package//.//}"
  cp "$test" "src/test/java/${package//.//}/"
  put catalog_test "$(basename "$test" .java)"
done

# 3. A throwaway PostgreSQL on 127.0.0.1, inside this container, for the bank's integration test (D-21).
export PGDATA=/tmp/pgdata
if ! initdb --username=bank --auth=trust --encoding=UTF8 -D "$PGDATA" > /tmp/postgres.log 2>&1 ||
   ! pg_ctl -D "$PGDATA" -l /tmp/postgres.log -w -o "-c listen_addresses=127.0.0.1 -c unix_socket_directories=/tmp -c fsync=off" start > /dev/null ||
   ! createdb -h 127.0.0.1 -U bank bank_test; then
  put build NOT_RUN
  put detail "the validator's PostgreSQL did not start: $(tail -5 /tmp/postgres.log | oneline)"
  exit 0
fi
export BANK_TEST_JDBC_URL=jdbc:postgresql://127.0.0.1:5432/bank_test BANK_TEST_POSTGRES_USER=bank BANK_TEST_POSTGRES_PASSWORD=validator

# 4. The trusted build and every test, offline. Test failures do not stop the build; the reports record them.
echo "Building and testing offline"
mvn -o -B -Dmaven.test.failure.ignore=true test > "$OUT/build.log" 2>&1
status=$?
pg_ctl -D "$PGDATA" -m immediate stop > /dev/null 2>&1
if [ "$status" -eq 0 ]; then put build SUCCESS; else put build FAILURE; fi
cp target/surefire-reports/TEST-*.xml "$OUT/reports/" 2>/dev/null
echo "Done: build exit status $status"
exit 0
