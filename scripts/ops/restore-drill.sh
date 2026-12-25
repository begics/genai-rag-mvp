#!/bin/sh
# Restores a backup written by backup.sh into throwaway containers on an internal network (no published ports, no
# credentials of the running stack) and checks that it is usable: checksums, the database restore with pgvector
# and the recorded Flyway version, every object the database references present in the RustFS copy, and the
# Keycloak copy starting with the rag realm. Everything it starts is removed afterwards; the backup is only read.
#
#   restore-drill.sh <backup folder>
set -eu

backup=${1:?usage: restore-drill.sh <backup folder>}
[ -f "$backup/manifest.txt" ] || { echo "No manifest.txt in $backup" >&2; exit 2; }
backup=$(cd "$backup" && pwd)
value() { sed -n "s/^$1=//p" "$backup/manifest.txt" | head -n 1; }
postgres_image=$(value postgres_image)
keycloak_image=$(value keycloak_image)
expected_flyway=$(value flyway)
run="rag-restore-drill-$$"
password=$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')
work=$(mktemp -d)
cleanup() {
  docker rm -f "$run-postgres" "$run-keycloak" >/dev/null 2>&1 || true
  docker volume rm "$run-keycloak-data" >/dev/null 2>&1 || true
  docker network rm "$run" >/dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM
fail() { echo "Restore drill FAILED: $*" >&2; exit 1; }
started=$(date +%s)

echo "Checking checksums"
if command -v sha256sum >/dev/null 2>&1; then
  (cd "$backup" && sha256sum -c --quiet SHA256SUMS) || fail "checksum mismatch"
else
  (cd "$backup" && shasum -a 256 -c --quiet SHA256SUMS) || fail "checksum mismatch"
fi

docker network create --internal "$run" > /dev/null
echo "Restoring the RAG database into a throwaway PostgreSQL"
docker run -d --name "$run-postgres" --network "$run" -e POSTGRES_USER=rag -e POSTGRES_DB=rag \
  -e POSTGRES_PASSWORD="$password" "$postgres_image" > /dev/null
attempt=0
until docker exec "$run-postgres" pg_isready -U rag -d rag > /dev/null 2>&1; do
  attempt=$((attempt + 1))
  [ "$attempt" -lt 60 ] || fail "the throwaway PostgreSQL did not start"
  sleep 1
done
sleep 2
docker exec -i "$run-postgres" pg_restore -U rag -d rag --no-owner --no-privileges --exit-on-error < "$backup/rag.dump" \
  || fail "pg_restore"
sql() { docker exec "$run-postgres" psql -U rag -d rag -tAc "$1"; }
[ "$(sql "select count(*) from pg_extension where extname = 'vector'")" = 1 ] || fail "pgvector missing"
flyway=$(sql "select version from flyway_schema_history where success order by installed_rank desc limit 1")
[ "$flyway" = "$expected_flyway" ] || fail "Flyway version $flyway, the backup recorded $expected_flyway"
echo "  Flyway $flyway; $(sql 'select count(*) from workspaces') workspaces, $(sql 'select count(*) from documents') documents, $(sql 'select count(*) from chunks') chunks"

audit_head=$(value audit_head)
if [ -n "$audit_head" ] && [ "$audit_head" != none ]; then
  [ "$(sql "select count(*) from audit_events where id = ${audit_head%%:*} and hash = '${audit_head#*:}'")" = 1 ] \
    || fail "the audit chain head recorded in the manifest is not in the restored database"
  echo "  the recorded audit chain head is in the database"
fi

if [ -f "$backup/rustfs.tar.gz" ]; then
  echo "Checking that every stored object the database references is in the RustFS copy"
  tar -tzf "$backup/rustfs.tar.gz" | sed -n 's|^\./[^/]*/\(.*\)/xl\.meta$|\1|p' | sort -u > "$work/objects"
  sql "select object_key from uploaded_objects where object_key is not null
       union select object_key from indexing_jobs where object_key is not null
       union select content_ref from indexing_jobs where content_ref is not null
       union select chunks_ref from indexing_jobs where chunks_ref is not null" | sort -u > "$work/references"
  missing=$(comm -23 "$work/references" "$work/objects" | wc -l | tr -d ' ')
  [ "$missing" = 0 ] || { comm -23 "$work/references" "$work/objects" | head -5 >&2; fail "$missing referenced objects missing"; }
  echo "  $(wc -l < "$work/references" | tr -d ' ') references, $(wc -l < "$work/objects" | tr -d ' ') stored objects, none missing"
fi

if [ -f "$backup/keycloak.tar.gz" ] && [ "$keycloak_image" != none ]; then
  echo "Starting a throwaway Keycloak on the copied data"
  docker volume create "$run-keycloak-data" > /dev/null
  docker run --rm --network none -v "$run-keycloak-data:/restore" -v "$backup:/backup:ro" \
    --entrypoint tar "$postgres_image" -xzf /backup/keycloak.tar.gz -C /restore
  # Keycloak runs as uid 1000; the copied files keep the owner they had in the running stack.
  docker run -d --name "$run-keycloak" --network "$run" -v "$run-keycloak-data:/opt/keycloak/data" \
    -e KC_HTTP_ENABLED=true -e KC_HEALTH_ENABLED=true "$keycloak_image" start-dev > /dev/null
  attempt=0
  until docker exec "$run-keycloak" bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080 &&
      printf "GET /realms/rag/.well-known/openid-configuration HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n" >&3 &&
      head -n 1 <&3 | grep -q " 200 "' > /dev/null 2>&1; do
    attempt=$((attempt + 1))
    [ "$attempt" -lt 90 ] || { docker logs --tail 20 "$run-keycloak" >&2; fail "Keycloak did not serve the rag realm"; }
    sleep 2
  done
  echo "  the rag realm is served"
fi
echo "Restore drill passed in $(( $(date +%s) - started )) s for $(basename "$backup")"
