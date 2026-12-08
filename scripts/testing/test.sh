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
#   scripts/testing/test.sh eval rag-live # opt-in end-to-end evaluation against dev_test_2 (paid Infomaniak calls)
#   scripts/testing/test.sh eval --list   # list all available evaluation suites
#   scripts/testing/test.sh eval --dry-run rag-live  # validate config without provider calls
#   scripts/testing/test.sh frontend      # browser smoke test of the static frontend (stubbed backend)
#   scripts/testing/test.sh               # default: everything except integration and load
#
# Any extra arguments are forwarded to Maven (e.g. `scripts/testing/test.sh unit -Dtest=FooTest`).

root=$(git rev-parse --show-toplevel)
cd "$root"

# The resource is shared with RagEvaluationTest; edit it to add or retire suites.
discover_eval_suites() {
  awk 'NF && $1 !~ /^#/ {print $1}' tests/rag-evaluation/src/test/resources/evaluation-suites.txt
}

profile=${1:-}
shift 2>/dev/null || true

case "$profile" in
  eval)
    suite=${1:-}
    if [ -z "$suite" ]; then
      echo "Usage: $0 eval <suite>" >&2
      echo "Run '$0 eval --list' to see available suites." >&2
      exit 2
    fi
    shift

    if [ "$suite" = "--list" ]; then
      echo "Available evaluation suites:"
      discover_eval_suites | while read -r s; do
        echo "  $s"
      done
      exit 0
    fi

    if [ "$suite" = "--dry-run" ]; then
      suite=${1:-}
      if [ -z "$suite" ]; then
        echo "Usage: $0 eval --dry-run <suite>" >&2
        exit 2
      fi
      shift
      echo "[DRY-RUN] Would run evaluation suite: $suite"
      echo "[DRY-RUN] Env file: ${RAG_EVAL_ENV_FILE:-.env.dev_test_2}"
      echo "[DRY-RUN] Maven: ./mvnw -B -pl tests/rag-evaluation -Pevaluation -Drag.evaluation.suite=$suite test"
      exit 0
    fi

    # Validate suite exists
    if ! discover_eval_suites | grep -qx "$suite"; then
      echo "Unknown evaluation suite: $suite" >&2
      echo "Run '$0 eval --list' to see available suites." >&2
      exit 2
    fi

    RAG_USAGE_RUN_ID=${RAG_USAGE_RUN_ID:-$(uuidgen | tr '[:upper:]' '[:lower:]')}
    RAG_USAGE_REPORT_DIR=${RAG_USAGE_REPORT_DIR:-tests/results/usage}
    export RAG_USAGE_RUN_ID RAG_USAGE_REPORT_DIR

    RAG_EVAL_ENV_FILE=${RAG_EVAL_ENV_FILE:-.env.dev_test_2} ./mvnw -B -pl tests/rag-evaluation -Pevaluation \
      -Drag.evaluation.suite="$suite" test "$@"
    ;;
  frontend)
    # Needs a Playwright Chromium: sh scripts/testing/install-playwright-browser.sh
    ./mvnw -B -pl tests/rag-evaluation -Pfrontend test "$@"
    ;;
  unit|integration|security|load|error|negative|all)
    ./mvnw -B -P"$profile" test "$@"
    ;;
  "")
    ./mvnw -B test "$@"
    ;;
  *)
    echo "Unknown test profile: $profile" >&2
    echo "Valid profiles: unit, integration, security, load, error, negative, all, frontend, eval" >&2
    exit 2
    ;;
esac
