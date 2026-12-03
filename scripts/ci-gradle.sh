#!/usr/bin/env bash
set -euo pipefail

# Keep strict verification on every invocation. Retry only dependency resolution
# failures that can reasonably be transient, never failed tests or integrity checks.
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
for attempt in 1 2 3; do
    set +e
    ./gradlew --dependency-verification strict --no-daemon --stacktrace "$@" 2>&1 | tee "$log"
    result=${PIPESTATUS[0]}
    set -e
    if [ "$result" -eq 0 ]; then exit 0; fi
    if grep -Eiq 'dependency verification failed|checksum.*(mismatch|failed)|verification metadata.*(invalid|missing)|tests? failed|there were failing tests|compilation error|lint found' "$log"; then
        exit "$result"
    fi
    if [ "$attempt" -eq 3 ]; then exit "$result"; fi
    if ! grep -Eiq '429 Too Many Requests|HTTP[^[:cntrl:]]*429|502 Bad Gateway|503 Service Unavailable|504 Gateway Timeout|Read timed out|Connection reset|could not resolve plugin artifact.*org\.jetbrains\.kotlin:kotlin-gradle-plugin' "$log"; then
        exit "$result"
    fi
    echo "Transient dependency resolution failure: retry $attempt/2"
    sleep "$((attempt * 30))"
done
