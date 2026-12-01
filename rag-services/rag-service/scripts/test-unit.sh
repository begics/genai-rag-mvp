#!/bin/sh
set -eu

echo "Running unit tests for rag-service..."
cd "$(dirname "$0")/../../.."
./mvnw -pl rag-services/rag-service -am test -Punit