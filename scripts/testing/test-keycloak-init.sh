#!/bin/sh
set -eu

# Runs admin-init.sh twice against a throwaway Keycloak (a fresh realm, then an existing one) and checks the
# hardening it applies: brute-force detection in both realms, login and admin events, and the application
# administrator's own password. Needs Docker; uses random passwords and removes everything afterwards.
cd "$(git rev-parse --show-toplevel)"
network="rag-keycloak-init-$$"
keycloak="rag-keycloak-init-server-$$"
image="rag-keycloak-init-test-$$:local"
kc_image=$(sed -n 's/^FROM \(quay.io\/keycloak\/keycloak:[^ ]*\) AS keycloak$/\1/p' platform-core/auth/keycloak/Dockerfile)
master_password="master-$(od -An -N12 -tx1 /dev/urandom | tr -d ' \n')"
realm_password="realm-$(od -An -N12 -tx1 /dev/urandom | tr -d ' \n')"
cleanup() {
  docker rm -f "$keycloak" >/dev/null 2>&1 || true
  docker network rm "$network" >/dev/null 2>&1 || true
  docker image rm "$image" >/dev/null 2>&1 || true
}
trap cleanup EXIT HUP INT TERM

docker build -q -f platform-core/auth/keycloak/Dockerfile -t "$image" . >/dev/null
docker network create "$network" >/dev/null
docker run -d --name "$keycloak" --network "$network" --network-alias keycloak \
  -e KC_BOOTSTRAP_ADMIN_USERNAME=admin -e KC_BOOTSTRAP_ADMIN_PASSWORD="$master_password" \
  -e KC_HEALTH_ENABLED=true -e KC_HTTP_ENABLED=true \
  -v "$PWD/platform-core/auth/keycloak/realm/rag-realm.json:/opt/keycloak/data/import/rag-realm.json:ro" \
  "$image" start-dev --import-realm >/dev/null

run_init() {
  docker run --rm --network "$network" \
    -v "$PWD/platform-core/auth/keycloak/init/admin-init.sh:/opt/admin-init.sh:ro" \
    -e KEYCLOAK_ADMIN_USERNAME=admin -e KEYCLOAK_ADMIN_PASSWORD="$master_password" \
    -e KEYCLOAK_REALM_ADMIN_PASSWORD="$realm_password" -e KEYCLOAK_ADMIN_EMAIL=admin@example.test \
    -e KEYCLOAK_ADMIN_FIRST_NAME=RAG -e KEYCLOAK_ADMIN_LAST_NAME=Administrator \
    --entrypoint /bin/sh "$kc_image" /opt/admin-init.sh
}

kcadm() {
  docker exec "$keycloak" /opt/keycloak/bin/kcadm.sh "$@"
}

fail() {
  echo "Keycloak init check failed: $*" >&2
  docker logs --tail 50 "$keycloak" >&2
  exit 1
}

run_init >/dev/null 2>&1 || { run_init; fail "first run of admin-init.sh"; }
run_init >/dev/null 2>&1 || { run_init; fail "second run of admin-init.sh"; }

kcadm config credentials --server http://localhost:8080 --realm master --user admin \
  --password "$master_password" --config /tmp/master.config >/dev/null
for realm in rag master; do
  settings=$(kcadm get "realms/$realm" --config /tmp/master.config \
    --fields bruteForceProtected,permanentLockout,failureFactor,eventsEnabled,adminEventsEnabled)
  echo "$settings" | grep -q '"bruteForceProtected" : true' || fail "$realm realm without brute-force detection"
  echo "$settings" | grep -q '"permanentLockout" : false' || fail "$realm realm locks accounts permanently"
  echo "$settings" | grep -q '"failureFactor" : 10' || fail "$realm realm with another failure limit"
done
rag=$(kcadm get realms/rag --config /tmp/master.config --fields eventsEnabled,adminEventsEnabled)
echo "$rag" | grep -q '"eventsEnabled" : true' || fail "rag realm without login events"
echo "$rag" | grep -q '"adminEventsEnabled" : true' || fail "rag realm without admin events"

# The application administrator signs in with its own password, not the master one.
kcadm config credentials --server http://localhost:8080 --realm rag --user admin \
  --password "$realm_password" --config /tmp/rag.config >/dev/null 2>&1 \
  || fail "the application administrator cannot sign in with KEYCLOAK_REALM_ADMIN_PASSWORD"
if kcadm config credentials --server http://localhost:8080 --realm rag --user admin \
  --password "$master_password" --config /tmp/wrong.config >/dev/null 2>&1; then
  fail "the application administrator still accepts the master password"
fi

# Ten wrong passwords lock the account for a while, even for the right one.
attempt=0
while [ "$attempt" -lt 10 ]; do
  kcadm config credentials --server http://localhost:8080 --realm rag --user admin \
    --password "wrong-$attempt" --config /tmp/wrong.config >/dev/null 2>&1 || true
  attempt=$((attempt + 1))
done
if kcadm config credentials --server http://localhost:8080 --realm rag --user admin \
  --password "$realm_password" --config /tmp/rag.config >/dev/null 2>&1; then
  fail "ten wrong passwords did not lock the account"
fi
echo "Keycloak init: brute-force detection, events and a separate administrator password are in place"
