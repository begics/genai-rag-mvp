#!/bin/sh
# Run from your workstation: uploads a git ref to the integration VM as a new release folder,
# copies the ignored env files from the current release, validates the Compose config and deploys.
#
#   release-integration-test.sh [--reset] [--skip-backup] [--host ssh-alias] [git-ref]
#
# Defaults: host "infomaniak", ref "main". Without --reset the stack is updated in place and all
# data survives. With --reset the running stack is first removed together with its VOLUMES and
# IMAGES (all indexed data and Keycloak data are lost); the new release is validated before that.
# Before either, the running stack is backed up on the VM with scripts/ops/backup.sh (kept in
# ~/backups/genai-rag-mvp); a failed backup stops the release. --skip-backup skips it and is refused
# together with --reset.
set -eu

host=infomaniak
ref=main
reset=0
backup=1
while [ $# -gt 0 ]; do
  case "$1" in
    --reset) reset=1 ;;
    --skip-backup) backup=0 ;;
    --host) host=${2:?--host needs a value}; shift ;;
    -*) echo "Unknown option: $1" >&2; exit 2 ;;
    *) ref=$1 ;;
  esac
  shift
done

if [ "$reset" -eq 1 ] && [ "$backup" -eq 0 ]; then
  echo "--reset deletes all data; it always takes a backup first and cannot be combined with --skip-backup." >&2
  exit 2
fi

root=$(cd "$(dirname "$0")/../.." && pwd)
cd "$root"
sha=$(git rev-parse --short "$ref")
release="integration-$(date +%Y%m%d)-$sha"
compose="docker compose --profile ragas --env-file .env --env-file .env.integration_test -f compose.yaml -f compose.integration_test.yaml"

echo "Uploading $ref ($sha) to $host:~/releases/$release"
current=$(ssh -o BatchMode=yes "$host" 'cd ~/releases && ls -td */ | while read d; do [ -f "$d.env.integration_test" ] && { echo "${d%/}"; break; }; done')
[ -n "$current" ] || { echo "No release with .env.integration_test found on $host" >&2; exit 1; }
[ "$current" != "$release" ] || { echo "Release $release is already the current one." >&2; exit 1; }
git archive --format=tar "$ref" | ssh -o BatchMode=yes "$host" "set -e
  mkdir -p ~/releases/$release && tar -x -C ~/releases/$release
  cd ~/releases && cp -p $current/.env $current/.env.integration_test $release/
  cd $release && $compose config --quiet && echo 'Compose config OK'"

if [ "$backup" -eq 1 ]; then
  echo "Backing up the running stack before the release"
  status=0
  ssh -o BatchMode=yes "$host" "cd ~/releases/$release && sh scripts/ops/backup.sh \
    --project genai-rag-mvp-integration --label before-$sha" || status=$?
  if [ "$status" -eq 3 ]; then
    echo "No running stack was found, so there was nothing to back up."
  elif [ "$status" -ne 0 ]; then
    echo "The backup failed, so the release was stopped; nothing was changed on the running stack." >&2
    exit 1
  fi
fi

if [ "$reset" -eq 1 ]; then
  echo "Removing the running stack, its volumes and images (release $current)"
  ssh -o BatchMode=yes "$host" "cd ~/releases/$current && $compose down -v --rmi all --remove-orphans"
fi

echo "Deploying $release (log: ~/releases/$release/deploy.log)"
# The exit status is captured before the output is filtered: a pipe would hide a failed build.
if ! ssh -o BatchMode=yes "$host" "cd ~/releases/$release && RAG_RELEASE_SHA=$sha RAG_GUARDRAILS_DENIED_TOPICS='synthetic blocked marker' RAG_TRACING_SAMPLING_PROBABILITY=0 \
  $compose up -d --build --wait --wait-timeout 1200 > deploy.log 2>&1; status=\$?
  grep -v -E 'Downloading|Extracting|Waiting|Pull complete|Download complete|Verifying' deploy.log | tail -30
  exit \$status"; then
  echo "Deploy of $release FAILED; see ~/releases/$release/deploy.log. Containers that were not recreated are still running." >&2
  echo "A transient registry or package-mirror error can be retried by running the compose command again in that folder." >&2
  exit 1
fi
ssh -o BatchMode=yes "$host" "docker compose -p genai-rag-mvp-integration ps --format '{{.Service}} {{.Status}}'"
echo "Release $release deployed. Previous release $current is kept for rollback."
