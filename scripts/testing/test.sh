#!/bin/sh
set -eu

# Friendly wrapper over the Maven test profiles defined in pom.xml.
#
# Usage:
#   scripts/testing/test.sh unit          # fast unit tests only (no Docker, no inference)
#   scripts/testing/test.sh integration   # Testcontainers-backed integration tests
#   scripts/testing/test.sh security      # OIDC/CSRF/authorization tests
#   scripts/testing/test.sh load          # opt-in load test (sets rag.load-tests=true)
#   scripts/testing/test.sh error         # error-path / fail-closed tests
#   scripts/testing/test.sh negative      # negative / rejection tests
#   scripts/testing/test.sh all           # everything, including load
#   scripts/testing/test.sh               # default: everything except integration and load
#
# Any extra arguments are forwarded to Maven (e.g. `scripts/testing/test.sh unit -Dtest=FooTest`).

root=$(git rev-parse --show-toplevel)
cd "$root"

profile=${1:-}
shift 2>/dev/null || true

case "$profile" in
  unit|integration|security|load|error|negative|all)
    ./mvnw -B -P"$profile" test "$@"
    ;;
  "")
    ./mvnw -B test "$@"
    ;;
  *)
    echo "Unknown test profile: $profile" >&2
    echo "Valid profiles: unit, integration, security, load, error, negative, all" >&2
    exit 2
    ;;
esac
