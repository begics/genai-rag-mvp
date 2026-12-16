#!/bin/sh
set -eu

root=$(cd "$(dirname "$0")/../.." && pwd)  # not git: VM release folders have no .git
cd "$root"

# Pass --with-deps to also install the browser's system libraries (CI runners).
./mvnw -B -pl tests/rag-evaluation \
  -Dexec.mainClass=com.microsoft.playwright.CLI \
  -Dexec.classpathScope=test \
  -Dexec.args="install ${1:-} chromium" \
  exec:java
