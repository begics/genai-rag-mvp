#!/bin/sh
set -eu

echo "Running E2E tests for rag-service..."
cd "$(dirname "$0")/../../.."
docker compose up --abort-on-container-exit rag-service file-service