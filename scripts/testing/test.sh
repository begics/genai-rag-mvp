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

# Map of evaluation suite names to their env file.
# Suites are discovered from the compiled test classes; this map provides env-file overrides.
eval_env_map() {
  case "$1" in
    rag-live|agent-live|hslu-live|ragas-live|extraction-live|browser-live|test-users|github-login)
      echo "${RAG_EVAL_ENV_FILE:-.env.dev_test_2}";;
    offline-smoke)
      echo "${RAG_EVAL_ENV_FILE:-.env.dev_test}";;
    preprod-*)
      echo "${RAG_EVAL_ENV_FILE:-.env.preprod_test}";;
    *)
      echo "${RAG_EVAL_ENV_FILE:-.env.dev_test_2}";;
  esac
}

# Discover available evaluation suites by scanning test class names.
# Suite classes end with "Evaluation.java" or "EvaluationTest.java" in com.begics.ragevaluation.
discover_eval_suites() {
  local test_dir="tests/rag-evaluation/src/test/java/com/begics/ragevaluation"
  if [ ! -d "$test_dir" ]; then
    return 0
  fi
  for f in "$test_dir"/*Evaluation*.java; do
    [ -f "$f" ] || continue
    local name
    name=$(basename "$f" .java)
    # Convert CamelCase to kebab-case for suite names
    local kebab
    kebab=$(echo "$name" | sed 's/\([a-z0-9]\)\([A-Z]\)/\1-\2/g' | tr '[:upper:]' '[:lower:]')
    echo "$kebab"
  done | sort -u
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
      echo "[DRY-RUN] Env file: $(eval_env_map "$suite")"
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

    eval_env_file=$(eval_env_map "$suite")

    # Preprod suites need code revision and worktree state tracking
    case "$suite" in
      preprod-*)
        eval_revision=$(git rev-parse HEAD) || exit 1
        eval_tree_state=clean
        if [ -n "$(git status --porcelain --untracked-files=normal)" ]; then
          eval_tree_state=dirty
        fi
        RAG_EVAL_CODE_REVISION="$eval_revision" RAG_EVAL_WORKTREE_STATE="$eval_tree_state" \
          RAG_EVAL_CLEANUP=${RAG_EVAL_CLEANUP:-ssh} \
            ./mvnw -B -pl tests/rag-evaluation -Pevaluation \
            -Drag.evaluation.suite="$suite" test "$@"
        exit $?
        ;;
    esac

    # Offline smoke needs dev_test stack running
    case "$suite" in
      offline-smoke)
        sh scripts/testing/require-dev-test.sh
        ;;
    esac

    RAG_EVAL_ENV_FILE="$eval_env_file" ./mvnw -B -pl tests/rag-evaluation -Pevaluation \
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
