#!/bin/sh
set -eu

echo "Running unit tests for file-service..."
cd "$(dirname "$0")/../../.."
./mvnw -pl rag-services/file-service -am test -Punit