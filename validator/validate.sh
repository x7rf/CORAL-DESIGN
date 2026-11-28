#!/bin/bash
# Trusted validation harness: one baseline or candidate run (FR-07, FR-09, FR-10, D-01, D-13, D-21).
# CORAL starts this image with no network, no mounts and limited memory, CPU and processes, copies the job into
# /work/input, waits, and copies /work/output back:
#   input/source/          a clean copy of the target revision (pom.xml, mvnw, .mvn, src)
#   input/candidate.diff   the candidate patch; absent for a baseline
#   input/catalog/*.java   the problem type's targeted test; absent for Unmatched
#   output/summary.properties   patch, changed, protected, release_revision, release_jar_sha256, catalog_test, build, detail
#   output/build.log, output/reports/TEST-*.xml
#   output/release/source/, output/release/bank.jar   for a candidate: the release it would deploy (D-11)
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

# 2. For a candidate, build the release it would deploy before any candidate code runs (D-11): the patched source,
#    its release id (bank/release-id.sh, the same id CORAL and the bank's /version use) and the runnable jar. The id
#    and the jar's checksum are printed now, so code that runs during the tests cannot swap the artifact later.
if [ -f "$IN/candidate.diff" ]; then
  revision=$(bash /opt/validator/release-id.sh "$JOB")
  echo "Packaging release $revision"
  if ! mvn -o -B -q -DskipTests package > "$OUT/build.log" 2>&1 || [ ! -f target/bank.jar ]; then
    put build FAILURE
    put detail "the release jar did not build"
    exit 0
  fi
  mkdir -p "$OUT/release/source"
  for input in pom.xml mvnw mvnw.cmd .mvn src; do
    [ -e "$input" ] && cp -R "$input" "$OUT/release/source/"
  done
  cp target/bank.jar "$OUT/release/bank.jar"
  sha=$(sha256sum target/bank.jar | cut -c1-64)
  put release_revision "$revision"
  put release_jar_sha256 "$sha"
  echo "RELEASE_REVISION=$revision"
  echo "RELEASE_JAR_SHA256=$sha"
fi

# 3. Add the targeted test after the protected-file check and the release build, so a patch can never change it and
#    it is never part of a release (D-01).
for test in "$IN"/catalog/*.java; do
  [ -f "$test" ] || continue
  package=$(sed -n 's/^package \([A-Za-z0-9_.]*\);.*/\1/p' "$test" | head -1)
  mkdir -p "src/test/java/${package//.//}"
  cp "$test" "src/test/java/${package//.//}/"
  put catalog_test "$(basename "$test" .java)"
done

# 4. A throwaway PostgreSQL on 127.0.0.1, inside this container, for the bank's integration test (D-21).
export PGDATA=/tmp/pgdata
if ! initdb --username=bank --auth=trust --encoding=UTF8 -D "$PGDATA" > /tmp/postgres.log 2>&1 ||
   ! pg_ctl -D "$PGDATA" -l /tmp/postgres.log -w -o "-c listen_addresses=127.0.0.1 -c unix_socket_directories=/tmp -c fsync=off" start > /dev/null ||
   ! createdb -h 127.0.0.1 -U bank bank_test; then
  put build NOT_RUN
  put detail "the validator's PostgreSQL did not start: $(tail -5 /tmp/postgres.log | oneline)"
  exit 0
fi
export BANK_TEST_JDBC_URL=jdbc:postgresql://127.0.0.1:5432/bank_test BANK_TEST_POSTGRES_USER=bank BANK_TEST_POSTGRES_PASSWORD=validator

# 5. The trusted build and every test, offline. Test failures do not stop the build; the reports record them.
echo "Building and testing offline"
mvn -o -B -Dmaven.test.failure.ignore=true test > "$OUT/build.log" 2>&1
status=$?
pg_ctl -D "$PGDATA" -m immediate stop > /dev/null 2>&1
if [ "$status" -eq 0 ]; then put build SUCCESS; else put build FAILURE; fi
cp target/surefire-reports/TEST-*.xml "$OUT/reports/" 2>/dev/null
echo "Done: build exit status $status"
exit 0
