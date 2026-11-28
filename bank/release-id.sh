#!/bin/bash
# Prints the bank's release id (D-11): "src-" plus the first 12 hex digits of a SHA-256 over the build inputs
# (pom.xml, mvnw, mvnw.cmd, .mvn/** and src/**), each fed as its relative path, a NUL byte, its content and a NUL
# byte, in byte order of the paths. CORAL computes the same value in TargetSource.revisionOf, so the id the bank
# reports on /version names exactly the source it was built from.
#   bank/release-id.sh [folder]     (default: the current folder)
set -euo pipefail
cd "${1:-.}"
find . -type f \( -path './pom.xml' -o -path './mvnw' -o -path './mvnw.cmd' -o -path './.mvn/*' -o -path './src/*' \) \
  | sed 's|^\./||' | LC_ALL=C sort \
  | while IFS= read -r file; do printf '%s\0' "$file"; cat -- "$file"; printf '\0'; done \
  | sha256sum | cut -c1-12 | sed 's/^/src-/'
