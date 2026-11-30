#!/bin/sh
set -eu

echo "Running integration tests for rag-service..."
cd "$(dirname "$0")/../../.."
./mvnw -pl rag-services/rag-service -am verify -Pintegration