#!/bin/sh
# dev_test (local models) is deactivated; dev_test_2 (Infomaniak) is the working environment.
# Scripts and suites that need dev_test call this first and stop unless it is explicitly allowed.
if [ "${RAG_ALLOW_DEV_TEST:-}" != "1" ]; then
  echo "dev_test is deactivated. Use dev_test_2 instead: sh scripts/testing/live-gate.sh" >&2
  echo "To run against dev_test anyway, set RAG_ALLOW_DEV_TEST=1." >&2
  exit 1
fi
