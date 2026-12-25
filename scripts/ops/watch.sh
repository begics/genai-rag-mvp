#!/bin/sh
# Checks a running stack once and prints one line per problem: containers, 5xx answers, failed indexing, provider
# spend, operating mode, disk space and backup age. Exit status 0: nothing to report, 1: problems, 2: wrong usage.
#
#   watch.sh [--project compose-project] [--minutes window] [--spend-chf limit] [--min-free-percent n]
#            [--backup-dir folder] [--max-backup-days n]
#
# Defaults: project genai-rag-mvp-integration, 15 minutes, CHF 4 a month, 10 % free disk, ~/backups/genai-rag-mvp,
# 7 days. It runs on the Docker host of the stack and changes nothing. With RAG_ALERT_URL set, the problems are also
# sent there as plain text (an ntfy topic, for example); they contain counts and service names, never content.
# Nothing schedules it: see docs/operations.md.
set -eu

project=genai-rag-mvp-integration
minutes=15
spend=4
min_free=10
backups="$HOME/backups/genai-rag-mvp"
max_days=7
while [ $# -gt 0 ]; do
  case "$1" in
    --project|--minutes|--spend-chf|--min-free-percent|--backup-dir|--max-backup-days)
      [ $# -ge 2 ] || { echo "$1 needs a value" >&2; exit 2; } ;;
    *) echo "Unknown argument: $1" >&2; exit 2 ;;
  esac
  case "$1" in
    --project) project=$2 ;;
    --backup-dir) backups=$2 ;;
    *)
      case "$2" in ''|*[!0-9]*) echo "$1 must be a whole number" >&2; exit 2 ;; esac
      case "$1" in
        --minutes) minutes=$2 ;;
        --spend-chf) spend=$2 ;;
        --min-free-percent) min_free=$2 ;;
        --max-backup-days) max_days=$2 ;;
      esac ;;
  esac
  shift 2
done

problems=$(mktemp)
trap 'rm -f "$problems"' EXIT
problem() { echo "$*" >> "$problems"; }

containers=$(docker ps -a --filter "label=com.docker.compose.project=$project" \
  --format '{{.Label "com.docker.compose.service"}}|{{.State}}|{{.Status}}') || { problem "Docker does not answer"; containers=""; }
if [ -z "$containers" ]; then
  problem "No containers of $project found"
fi
echo "$containers" | while IFS='|' read -r service state status; do
  case "$service:$state:$status" in
    ::*) ;;
    *-init:exited:"Exited (0)"*) ;;
    *:running:*unhealthy*) problem "$service is unhealthy" ;;
    *:running:*) ;;
    *) problem "$service is $state ($status)" ;;
  esac
done

container() {
  docker ps -q --filter "label=com.docker.compose.project=$project" --filter "label=com.docker.compose.service=$1" | head -n 1
}
frontend=$(container frontend)
if [ -n "$frontend" ]; then
  errors=$(docker logs --since "${minutes}m" "$frontend" 2>/dev/null | grep -cE '" 5[0-9][0-9] [0-9]+ "' || true)
  [ "${errors:-0}" -eq 0 ] || problem "$errors answers with a server error (5xx) in the last $minutes minutes"
fi

postgres=$(container postgres)
sql() { docker exec "$postgres" sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tAc "$1"' sh "$1"; }
if [ -n "$postgres" ]; then
  if row=$(sql "select
      (select count(*) from indexing_jobs where status in ('FAILED', 'DEAD_LETTER')
          and updated_at > now() - interval '$minutes minutes'),
      (select coalesce(sum(estimated_cost), 0) >= $spend from provider_usage_calls
          where started_at >= date_trunc('month', now() at time zone 'UTC') at time zone 'UTC'),
      coalesce((select mode from operating_mode where id = 1), 'NORMAL')"); then
    failed=$(echo "$row" | cut -d'|' -f1)
    [ "$failed" = 0 ] || problem "$failed files failed to index in the last $minutes minutes"
    [ "$(echo "$row" | cut -d'|' -f2)" = f ] || problem "Known provider spend this month reached CHF $spend"
    mode=$(echo "$row" | cut -d'|' -f3)
    [ "$mode" = NORMAL ] || problem "The service is in operating mode $mode"
  else
    problem "The database does not answer"
  fi
fi

used=$(df -Pk "$HOME" | awk 'NR == 2 { sub(/%/, "", $5); print $5 }')
[ $((100 - used)) -ge "$min_free" ] || problem "Only $((100 - used)) % of the disk is free"

newest=$(ls -1 "$backups" 2>/dev/null | grep -E '^[0-9]{8}T[0-9]{6}Z-' | sort | tail -n 1 || true)
if [ -z "$newest" ]; then
  problem "No backup in $backups"
elif [ -n "$(find "$backups/$newest" -prune -mtime "+$max_days")" ]; then
  problem "The newest backup is more than $max_days days old"
fi

if [ ! -s "$problems" ]; then
  echo "$project: nothing to report"
  exit 0
fi
sed "s/^/$project: /" "$problems"
if [ -n "${RAG_ALERT_URL:-}" ]; then
  sed "s/^/$project: /" "$problems" | curl -fsS --max-time 20 -o /dev/null -H 'Content-Type: text/plain' \
    --data-binary @- "$RAG_ALERT_URL" || echo "The alert could not be sent" >&2
fi
exit 1
