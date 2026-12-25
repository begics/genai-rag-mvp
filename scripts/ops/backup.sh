#!/bin/sh
# Backs up a running stack on the Docker host it runs on: the RAG database (pg_dump), the RustFS object store and
# the Keycloak data, each checked after writing, with a manifest of checksums and versions. Old backups beyond
# --keep are removed from the backup folder.
#
#   backup.sh [--project compose-project] [--dir folder] [--keep count] [--label text]
#
# Defaults: project genai-rag-mvp-integration, folder ~/backups/genai-rag-mvp, keep 5. Exit status 3 means no
# running stack was found (nothing to back up), 4 that the disk is too full for another backup. RustFS and Keycloak are paused for the few seconds their files are
# copied, so the copy is consistent; the database dump runs first, so every object it references was already
# written. Backups stay on this host: copy them elsewhere with fetch-backup.sh. Check a backup with
# restore-drill.sh.
set -eu

project=genai-rag-mvp-integration
dir="$HOME/backups/genai-rag-mvp"
keep=5
label=manual
while [ $# -gt 0 ]; do
  case "$1" in
    --project) project=${2:?--project needs a value}; shift ;;
    --dir) dir=${2:?--dir needs a value}; shift ;;
    --keep) keep=${2:?--keep needs a value}; shift ;;
    --label) label=${2:?--label needs a value}; shift ;;
    *) echo "Unknown argument: $1" >&2; exit 2 ;;
  esac
  shift
done
case "$keep" in ''|*[!0-9]*|0) echo "--keep must be a positive number" >&2; exit 2 ;; esac
case "$label" in *[!A-Za-z0-9._-]*) echo "--label may only contain letters, digits, '.', '_' and '-'" >&2; exit 2 ;; esac

container() {
  docker compose -p "$project" ps -q "$1" 2>/dev/null | head -n 1
}
postgres=$(container postgres)
rustfs=$(container rustfs)
keycloak=$(container keycloak)
if [ -z "$postgres" ]; then
  echo "No running postgres service in Compose project $project; nothing to back up." >&2
  exit 3
fi

umask 077
mkdir -p "$dir"
chmod 700 "$dir"
# Every release adds a backup; refuse to start one that may not fit, rather than filling the disk the stack runs on.
# The estimate is twice the newest backup (or 2 GB without one), plus 1 GB to spare.
newest=$(ls -1 "$dir" | grep -E '^[0-9]{8}T[0-9]{6}Z-' | sort | tail -n 1 || true)
needed_kb=2097152
if [ -n "$newest" ]; then
  needed_kb=$(( $(du -sk "$dir/$newest" | cut -f1) * 2 ))
fi
needed_kb=$((needed_kb + 1048576))
free_kb=$(df -Pk "$dir" | awk 'NR == 2 { print $4 }')
if [ "$free_kb" -lt "$needed_kb" ]; then
  echo "Only $((free_kb / 1024)) MB free in $dir, about $((needed_kb / 1024)) MB needed; remove old backups or use --keep." >&2
  exit 4
fi
target="$dir/$(date -u +%Y%m%dT%H%M%SZ)-$label"
mkdir "$target"
paused=""
cleanup() {
  status=$?
  for id in $paused; do docker unpause "$id" >/dev/null 2>&1 || true; done
  if [ "$status" -ne 0 ]; then
    rm -rf "$target"
    echo "Backup FAILED; nothing was kept." >&2
  fi
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM

sum() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum "$@"; else shasum -a 256 "$@"; fi
}

started=$(date +%s)
echo "Dumping the RAG database"
docker exec "$postgres" sh -c 'pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc' > "$target/rag.dump"
docker exec -i "$postgres" pg_restore -l < "$target/rag.dump" > /dev/null
flyway=$(docker exec "$postgres" sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tAc \
  "select version from flyway_schema_history where success order by installed_rank desc limit 1"')
# The newest link of the audit chain, kept outside the database: a rewritten audit trail no longer contains the head an
# earlier backup recorded. The backup is still taken then, because it is evidence.
audit_sql() { docker exec "$postgres" sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -tAc "$1"' sh "$1"; }
audit_head=none
audit_check=first
if [ "$(audit_sql "select to_regclass('public.audit_events') is not null")" = t ]; then
  audit_head=$(audit_sql "select id || ':' || hash from audit_events order by id desc limit 1")
  earlier=""
  [ -z "$newest" ] || earlier=$(sed -n 's/^audit_head=\([0-9][0-9]*:[0-9a-f]\{64\}\)$/\1/p' "$dir/$newest/manifest.txt" | head -n 1)
  if [ -n "$earlier" ]; then
    audit_check=ok
    if [ "$(audit_sql "select count(*) from audit_events where id = ${earlier%%:*} and hash = '${earlier#*:}'")" != 1 ]; then
      audit_check=MISMATCH
      echo "WARNING: the audit trail no longer contains the record that backup $newest noted; treat it as an incident." >&2
    fi
  fi
fi
postgres_image=$(docker inspect -f '{{.Config.Image}}' "$postgres")

# The volume is read through a throwaway container of the postgres image, which has tar.
archive() {
  id=$1
  path=$2
  file=$3
  shift 3
  docker pause "$id" > /dev/null
  paused="$paused $id"
  docker run --rm --network none --volumes-from "$id:ro" --entrypoint tar "$postgres_image" \
    -C "$path" "$@" -czf - . > "$target/$file"
  docker unpause "$id" > /dev/null
  paused=$(echo "$paused" | sed "s/ $id//")
  gzip -t "$target/$file"
}

rustfs_image=none
if [ -n "$rustfs" ]; then
  echo "Copying the RustFS object store"
  archive "$rustfs" /data rustfs.tar.gz
  rustfs_image=$(docker inspect -f '{{.Config.Image}}' "$rustfs")
fi
keycloak_image=none
if [ -n "$keycloak" ]; then
  echo "Copying the Keycloak data"
  archive "$keycloak" /opt/keycloak/data keycloak.tar.gz --exclude=./import --exclude=./tmp
  keycloak_image=$(docker inspect -f '{{.Config.Image}}' "$keycloak")
fi

release=$(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$(container rag-service)" 2>/dev/null \
  | sed -n 's/^RAG_RELEASE_SHA=//p' | head -n 1)
{
  echo "created=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  echo "project=$project"
  echo "label=$label"
  echo "release=${release:-unknown}"
  echo "flyway=$flyway"
  echo "audit_head=${audit_head:-none}"
  echo "audit_check=$audit_check"
  echo "postgres_image=$postgres_image"
  echo "rustfs_image=$rustfs_image"
  echo "keycloak_image=$keycloak_image"
  echo "seconds=$(( $(date +%s) - started ))"
} > "$target/manifest.txt"
(cd "$target" && sum ./*.dump ./*.tar.gz > SHA256SUMS)

# Retention: only folders this script wrote (a timestamped name and a manifest) are removed.
ls -1 "$dir" | grep -E '^[0-9]{8}T[0-9]{6}Z-' | sort -r | tail -n +"$((keep + 1))" | while read -r old; do
  if [ -f "$dir/$old/manifest.txt" ]; then
    rm -rf "${dir:?}/$old"
    echo "Removed old backup $old"
  fi
done
echo "Backup written to $target ($(du -sh "$target" | cut -f1), Flyway $flyway)"
