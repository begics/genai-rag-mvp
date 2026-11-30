#!/bin/sh
set -eu

attempts=0
until /opt/keycloak/bin/kcadm.sh config credentials \
  --server http://keycloak:8080 --realm master \
  --user "$KEYCLOAK_ADMIN_USERNAME" --password "$KEYCLOAK_ADMIN_PASSWORD" \
  >/dev/null 2>&1; do
  attempts=$((attempts + 1))
  if [ "$attempts" -ge 60 ]; then
    if [ -n "$(wget -qO- http://keycloak:8080/realms/rag/.well-known/openid-configuration 2>/dev/null || true)" ]; then
      echo "Keycloak realm already initialized; skipping bootstrap updates because master credentials differ." >&2
      exit 0
    fi
    echo "Unable to authenticate to Keycloak and the rag realm is unavailable." >&2
    exit 1
  fi
  sleep 2
done

/opt/keycloak/bin/kcadm.sh update realms/rag -s registrationEmailAsUsername=false
if ! /opt/keycloak/bin/kcadm.sh get users -r rag \
  -q username="$KEYCLOAK_ADMIN_USERNAME" \
  | grep -Fq "\"username\" : \"$KEYCLOAK_ADMIN_USERNAME\""; then
  /opt/keycloak/bin/kcadm.sh create users -r rag \
    -s username="$KEYCLOAK_ADMIN_USERNAME" -s email="$KEYCLOAK_ADMIN_EMAIL" \
    -s firstName="$KEYCLOAK_ADMIN_FIRST_NAME" -s lastName="$KEYCLOAK_ADMIN_LAST_NAME" \
    -s emailVerified=true -s enabled=true
  /opt/keycloak/bin/kcadm.sh set-password -r rag \
    --username "$KEYCLOAK_ADMIN_USERNAME" --new-password "$KEYCLOAK_ADMIN_PASSWORD"
fi

user_id=$(/opt/keycloak/bin/kcadm.sh get users -r rag \
  -q username="$KEYCLOAK_ADMIN_USERNAME" \
  | sed -n 's/.*"id" : "\([^"]*\)".*/\1/p' | head -n 1)
if [ -z "$user_id" ]; then
  echo "Unable to find the configured Keycloak realm admin user." >&2
  exit 1
fi
/opt/keycloak/bin/kcadm.sh update "users/$user_id" -r rag \
  -s firstName="$KEYCLOAK_ADMIN_FIRST_NAME" -s lastName="$KEYCLOAK_ADMIN_LAST_NAME"
/opt/keycloak/bin/kcadm.sh add-roles -r rag \
  --uusername "$KEYCLOAK_ADMIN_USERNAME" --rolename ADMIN
client_id=$(/opt/keycloak/bin/kcadm.sh get clients -r rag -q clientId=rag-assistant \
  | sed -n 's/.*"id" : "\([^"]*\)".*/\1/p' | head -n 1)
if [ -z "$client_id" ]; then
  echo "Unable to find the rag-assistant OIDC client." >&2
  exit 1
fi
/opt/keycloak/bin/kcadm.sh update "clients/$client_id" -r rag \
  -s 'redirectUris=["http://localhost:8080/login/oauth2/code/keycloak","https://app.localhost/login/oauth2/code/keycloak","https://ai-rag.begic.ch/login/oauth2/code/keycloak"]' \
  -s 'webOrigins=["http://localhost:8080","https://app.localhost","https://ai-rag.begic.ch"]' \
  -s 'attributes={"pkce.code.challenge.method":"S256","post.logout.redirect.uris":"http://localhost:8080/*##https://app.localhost/*##https://ai-rag.begic.ch/*"}'