#!/bin/sh
set -eu

# Friendly wrapper over the Maven test lanes defined in pom.xml. The lane follows the class name:
# *Test runs in surefire (no Docker), *IT runs in failsafe (Testcontainers, needs Docker).
#
# Usage:
#   scripts/testing/test.sh               # default, same as CI: unit + integration tests + coverage gate
#   scripts/testing/test.sh unit          # fast loop: *Test only (no Docker, no inference, no coverage gate)
#   scripts/testing/test.sh tag security  # only tests tagged security|error|negative, in both lanes
#   scripts/testing/test.sh load          # opt-in load regression (RagServiceLoadTest)
#   RAG_CONFIRM_PAID_EVALUATION=YES scripts/testing/test.sh eval rag-live # paid evaluation against dev_test_2
#   scripts/testing/test.sh eval --list   # list all available evaluation suites
#   scripts/testing/test.sh eval --dry-run rag-live  # validate config without provider calls
#   scripts/testing/test.sh frontend      # browser smoke test of the static frontend (stubbed backend)
#   RAG_PROXY_BASE_URL=https://rag.example scripts/testing/test.sh proxy-upload
#
# Any extra arguments are forwarded to Maven (e.g. `scripts/testing/test.sh unit -Dtest=FooTest`,
# or `scripts/testing/test.sh -Dit.test=SqlInjectionIT` for one integration test).

root=$(cd "$(dirname "$0")/../.." && pwd)  # not git: VM release folders have no .git
cd "$root"

# The resource is shared with RagEvaluationTest; edit it to add or retire suites.
discover_eval_suites() {
  awk 'NF && $1 !~ /^#/ {print $1}' tests/rag-evaluation/src/test/resources/evaluation-suites.txt
}

validate_eval_catalog() {
  awk '
    function fail(message) {
      print "Invalid evaluation suite catalog: " message > "/dev/stderr"
      failed = 1
      exit 2
    }
    NF && $1 !~ /^#/ {
      if (NF != 4) fail("expected four fields: " $0)
      if ($1 !~ /^[a-z][a-z0-9-]*$/) fail("invalid suite ID: " $1)
      if ($4 != "PAID" && $4 != "NO_INFERENCE") fail("unknown cost category for " $1 ": " $4)
      if (seen[$1]++) fail("duplicate suite ID: " $1)
      count++
    }
    END {
      if (!failed && count == 0) fail("catalog is empty")
    }
  ' tests/rag-evaluation/src/test/resources/evaluation-suites.txt
}

lookup_eval_cost() {
  awk -v requested="$1" '
    NF && $1 !~ /^#/ && $1 == requested {print $4; found++}
    END {if (found != 1) exit 2}
  ' tests/rag-evaluation/src/test/resources/evaluation-suites.txt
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
    validate_eval_catalog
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
      cost=$(lookup_eval_cost "$suite") || {
        echo "Unknown evaluation suite: $suite" >&2
        echo "Run '$0 eval --list' to see available suites." >&2
        exit 2
      }
      echo "[DRY-RUN] Would run evaluation suite: $suite"
      echo "[DRY-RUN] Cost category: $cost"
      echo "[DRY-RUN] Env file: ${RAG_EVAL_ENV_FILE:-.env.dev_test_2}"
      echo "[DRY-RUN] Maven: ./mvnw -B -pl tests/rag-evaluation -Pevaluation -Drag.evaluation.suite=$suite test"
      exit 0
    fi

    # Validate the exact suite ID and its cost classification before dispatch.
    if ! cost=$(lookup_eval_cost "$suite"); then
      echo "Unknown evaluation suite: $suite" >&2
      echo "Run '$0 eval --list' to see available suites." >&2
      exit 2
    fi
    if [ "$cost" = "PAID" ] && [ "${RAG_CONFIRM_PAID_EVALUATION:-}" != "YES" ]; then
      echo "Refusing paid evaluation without RAG_CONFIRM_PAID_EVALUATION=YES." >&2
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
    python3 scripts/testing/check-frontend-assets.py
    node frontend-service/public/mockups/generate-views.mjs frontend-service/public
    # Each test JVM leaves its raw coverage here; stale files from an earlier run would be merged in.
    rm -rf tests/rag-evaluation/target/frontend-js-coverage
    ./mvnw -B -pl tests/rag-evaluation -Pfrontend test "$@"
    ;;
  proxy-upload)
    python3 scripts/testing/upload-proxy-smoke.py
    ;;
  unit)
    ./mvnw -B test "$@"
    ;;
  tag)
    tag=${1:-}
    if [ -z "$tag" ]; then
      echo "Usage: $0 tag <security|error|negative>" >&2
      exit 2
    fi
    shift
    # A subset cannot meet the coverage floor, so the gate is reported but not enforced.
    ./mvnw -B verify -Dsurefire.groups="$tag" -Dgroups="$tag" -Djacoco.haltOnFailure=false "$@"
    ;;
  load)
    ./mvnw -B -Pload -pl rag-services/rag-service -am verify "$@"
    ;;
  "")
    ./mvnw -B verify "$@"
    ;;
  *)
    echo "Unknown test lane: $profile" >&2
    echo "Valid lanes: (none), unit, tag <name>, load, frontend, proxy-upload, eval" >&2
    exit 2
    ;;
esac
