#!/bin/sh
set -eu

echo "Running integration tests for file-service..."
cd "$(dirname "$0")/../../.."
./mvnw -pl rag-services/file-service -am verify -Pintegration