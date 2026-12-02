#!/bin/sh
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

./mvnw -B -pl tests/rag-evaluation \
  -Dexec.mainClass=com.microsoft.playwright.CLI \
  -Dexec.classpathScope=test \
  -Dexec.args="install chromium" \
  exec:java
