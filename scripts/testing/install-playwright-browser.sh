#!/bin/sh
set -eu

root=$(git rev-parse --show-toplevel)
cd "$root"

# Pass --with-deps to also install the browser's system libraries (CI runners).
./mvnw -B -pl tests/rag-evaluation \
  -Dexec.mainClass=com.microsoft.playwright.CLI \
  -Dexec.classpathScope=test \
  -Dexec.args="install ${1:-} chromium" \
  exec:java
