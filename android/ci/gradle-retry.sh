#!/usr/bin/env bash
# Runs ./gradlew with the given arguments, retrying when dependency downloads fail. Maven Central answers
# 429 to the shared runner IP now and then (seen 2026-11-21); a failing test or compile also retries
# but fails the same way three times, so the cost of a real failure is two extra runs.
set -u
for attempt in 1 2 3; do
  ./gradlew "$@" && exit 0
  rc=$?
  echo "gradle attempt $attempt failed (exit $rc)"
  [ "$attempt" = 3 ] || sleep 45
done
exit "${rc:-1}"
