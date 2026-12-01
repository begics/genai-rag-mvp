#!/bin/sh
set -eu

echo "Running E2E tests for file-service..."
cd "$(dirname "$0")/../../.."
docker compose up --abort-on-container-exit file-service