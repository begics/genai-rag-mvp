#!/bin/sh
# Runs a command and retries it only when it failed because Maven Central rate limited the
# download (HTTP 429). Any other failure is returned at once, so a real test or build failure is
# never retried. Used by CI for every step that resolves artifacts with Maven, including the
# Maven runs inside the Docker image builds.
#
# Usage: scripts/testing/retry-on-rate-limit.sh <command> [args...]
#   RETRY_ATTEMPTS       total attempts (default 3)
#   RETRY_DELAY_SECONDS  base wait; attempt n waits n times this (default 30)
#   MAVEN_MIRROR_URL     mirror base used after the first rate-limited attempt
set -u

if [ "$#" -eq 0 ]; then
  echo "Usage: $0 <command> [args...]" >&2
  exit 2
fi

attempts=${RETRY_ATTEMPTS:-3}
delay=${RETRY_DELAY_SECONDS:-30}
log=$(mktemp)
status_file=$(mktemp)
trap 'rm -f "$log" "$status_file"' EXIT

# Maven resolver, the Maven wrapper's distribution download and Docker build output word it differently.
rate_limited='HTTP Status: 429|status 429|status code: 429|response code: 429|Too Many Requests'

attempt=1
while :; do
  # POSIX sh has no pipefail, so the command's own exit status travels through a file.
  { "$@" 2>&1; echo "$?" >"$status_file"; } | tee "$log"
  status=$(cat "$status_file")
  if [ "$status" -eq 0 ]; then
    exit 0
  fi
  if ! grep -Eq "$rate_limited" "$log"; then
    exit "$status"
  fi
  if [ "$attempt" -ge "$attempts" ]; then
    echo "Still rate limited by Maven Central after $attempts attempts." >&2
    exit "$status"
  fi
  wait=$((attempt * delay))
  attempt=$((attempt + 1))
  # Retries resolve from a mirror of Maven Central, which has no per-client rate limit. The first
  # attempt always uses Maven Central, so brand-new releases are never missing. A caller's own
  # settings file or MVNW_REPOURL is left alone. The mirror settings are appended to any existing
  # MAVEN_ARGS: GitHub's runners preset MAVEN_ARGS=-ntp. Docker builds receive both as build args.
  if [ -f .mvn/mirror-settings.xml ] && [ -z "${MVNW_REPOURL:-}" ]; then
    case " ${MAVEN_ARGS:-} " in
      *" -s "*|*" --settings"*) ;;
      *)
        MAVEN_ARGS="${MAVEN_ARGS:+$MAVEN_ARGS }-s .mvn/mirror-settings.xml"
        MVNW_REPOURL="${MAVEN_MIRROR_URL:-https://maven-central.storage-download.googleapis.com/maven2}"
        export MAVEN_ARGS MVNW_REPOURL
        echo "Switching to the Maven Central mirror for the remaining attempts." >&2
        ;;
    esac
  fi
  echo "Maven Central rate limited the download (HTTP 429); retrying in ${wait}s (attempt $attempt/$attempts)." >&2
  sleep "$wait"
done
