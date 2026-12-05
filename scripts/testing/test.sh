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
#   scripts/testing/test.sh frontend      # browser smoke test of the static frontend (stubbed backend)
#   scripts/testing/test.sh               # default: everything except integration and load
#
# Any extra arguments are forwarded to Maven (e.g. `scripts/testing/test.sh unit -Dtest=FooTest`).

root=$(git rev-parse --show-toplevel)
cd "$root"

profile=${1:-}
shift 2>/dev/null || true

case "$profile" in
  eval)
    suite=${1:-}
    if [ -z "$suite" ]; then
      echo "Usage: $0 eval <suite>" >&2
      exit 2
    fi
    shift
    RAG_USAGE_RUN_ID=${RAG_USAGE_RUN_ID:-$(uuidgen | tr '[:upper:]' '[:lower:]')}
    RAG_USAGE_REPORT_DIR=${RAG_USAGE_REPORT_DIR:-tests/results/usage}
    export RAG_USAGE_RUN_ID RAG_USAGE_REPORT_DIR
    case "$suite" in
      rag-live|agent-live|hslu-live|extraction-live|browser-live|test-users|github-login)
        eval_env_file=${RAG_EVAL_ENV_FILE:-.env.dev_test_2}
        ;;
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
      *)
        # Every other suite needs the local-model dev_test stack.
        sh scripts/testing/require-dev-test.sh
        eval_env_file=${RAG_EVAL_ENV_FILE:-.env.dev_test}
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
